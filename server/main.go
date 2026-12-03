package main

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"net"
	"net/http"
	"net/netip"
	"os"
	"os/signal"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/pion/dtls/v3"
	"github.com/pion/dtls/v3/pkg/crypto/selfsign"
	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/device"
)

// ==================== Main ====================

func main() {
	listen := flag.String("listen", "0.0.0.0:56000", "DTLS адрес")
	listenDirect := flag.String("listen-direct", "", "адрес для клиентов без DTLS (RTP-obfs AEAD напрямую); пусто = выключено")
	listenRaw := flag.String("listen-raw", "", "адрес для raw-IP клиентов без WireGuard (свой TUN/NAT); пусто = выключено")
	nativeOnly := flag.Bool("native-only", false, "DTLS-SRTP и WRAP-SRTP на основном UDP-порту без WireGuard")
	adminListen := flag.String("admin-listen", "", "HTTPS адрес admin API; пусто = выключено")
	adminTokenFile := flag.String("admin-token-file", "", "файл токена admin API")
	adminCert := flag.String("admin-cert", "", "TLS сертификат admin API")
	adminKey := flag.String("admin-key", "", "TLS ключ admin API")
	wgPort := flag.Int("wg-port", defaultInternalWGPort, "WireGuard UDP порт")
	configDir := flag.String("config-dir", "/etc/wdtt", "директория конфигурации")
	mainPass := flag.String("password", "", "пароль владельца")
	mainPassFile := flag.String("password-file", "", "файл пароля владельца")
	adminID := flag.String("admin", "", "Telegram Admin ID")
	botToken := flag.String("bot-token", "", "Telegram Bot Token")
	botTokenFile := flag.String("bot-token-file", "", "файл Telegram Bot Token")
	dnsFlag := flag.String("dns", "8.8.8.8", "DNS серверы для клиентов")
	iface := flag.String("iface", "", "имя WireGuard TUN (в режиме --instance: mrtt1)")
	tunAddr := flag.String("tun-addr", "", "IPv4-адрес шлюза WireGuard в формате CIDR /24")
	instance := flag.String("instance", "", "имя экземпляра под управлением панели")
	flag.BoolVar(&noNAT, "no-nat", false, "не менять sysctl, NAT и правила файрвола")
	noWeb := flag.Bool("no-web", false, "выключить HTTP API и HTTPS admin API")
	bindings := flag.String("turn-bindings", "", "закрытый JSON-реестр привязок TURN для HTTPS API")
	maxAccounts := flag.String("provider-accounts-dir", "", "закрытая директория зашифрованных аккаунтов VK/MAX")
	maxKeyFile := flag.String("provider-key-file", "", "файл ключа шифрования аккаунтов (32 байта в base64)")
	maxImport := flag.String("provider-import", "", "импортировать аккаунт с указанным ID из stdin и выйти")
	providerList := flag.Bool("provider-list", false, "вывести идентификаторы привязанных аккаунтов")
	providerRemove := flag.String("provider-remove", "", "удалить аккаунт и отозвать его привязки")
	issueBinding := flag.Bool("issue-turn-binding", false, "выдать ключи MRTT по JSON из stdin")
	manageLimitsFlag := flag.Bool("worker-limits", false, "лимиты потоков привязок: JSON-запрос get/account/config на stdin")
	manageExitsFlag := flag.Bool("exits", false, "выходы каскада: JSON-запрос get/set/config на stdin")
	listBindings := flag.Bool("list-turn-bindings", false, "вывести аккаунты VK/MAX конфигов из JSON {\"passwords\":[...]} на stdin")
	flag.StringVar(maxAccounts, "max-accounts-dir", "", "совместимость: --provider-accounts-dir")
	flag.StringVar(maxKeyFile, "max-key-file", "", "совместимость: --provider-key-file")
	flag.StringVar(maxImport, "max-import", "", "совместимость: --provider-import")
	desired := flag.String("desired", "", "путь к JSON со списком паролей панели")
	routingTemplate := flag.String("routing-template", "", "файл доменов для app_routing.template_domains")
	flag.Int("max-passwords", 0, "совместимость с панелью; не ограничивает число паролей")
	flag.Parse()
	// The Android owner tools provision these private files on app-managed VPSes.
	if !*noWeb && *adminListen != "" && *configDir == "/etc/wdtt" && *instance == "" {
		if candidate := filepath.Join(*configDir, "turn-bindings.json"); *bindings == "" {
			if _, err := os.Stat(candidate); err == nil {
				*bindings = candidate
			}
		}
		if candidate := filepath.Join(*configDir, "max-accounts"); *bindings != "" && *maxAccounts == "" && *maxKeyFile == "" {
			if _, err := os.Stat(candidate); err == nil {
				*maxAccounts = candidate
				*maxKeyFile = filepath.Join(*configDir, "max.key")
			}
		}
	}
	if *manageLimitsFlag {
		reply, err := manageWorkerLimits(filepath.Join(*configDir, "worker-limits.json"), os.Stdin)
		if err != nil {
			log.Fatal(err)
		}
		if err := json.NewEncoder(os.Stdout).Encode(reply); err != nil {
			log.Fatal(err)
		}
		return
	}
	workerLimitsFile = filepath.Join(*configDir, "worker-limits.json")
	if *manageExitsFlag {
		reply, err := manageExits(filepath.Join(*configDir, "exits.json"), os.Stdin)
		if err != nil {
			log.Fatal(err)
		}
		if err := json.NewEncoder(os.Stdout).Encode(reply); err != nil {
			log.Fatal(err)
		}
		return
	}
	if *listBindings {
		listed, err := listConfigBindings(*bindings, os.Stdin)
		if err != nil {
			log.Fatal(err)
		}
		if err := json.NewEncoder(os.Stdout).Encode(listed); err != nil {
			log.Fatal(err)
		}
		return
	}
	var accountProvider *accountBindingProvider
	if *maxAccounts != "" || *maxKeyFile != "" || *maxImport != "" || *providerList || *providerRemove != "" || *issueBinding {
		store, err := openMAXAccountStore(*maxAccounts, *maxKeyFile)
		if err != nil {
			log.Fatal(err)
		}
		if *maxImport != "" {
			if err := store.importAccount(*maxImport, os.Stdin); err != nil {
				log.Fatal(err)
			}
			return
		}
		if *providerList {
			accounts, err := store.listAccounts()
			if err != nil {
				log.Fatal(err)
			}
			if err := json.NewEncoder(os.Stdout).Encode(accounts); err != nil {
				log.Fatal(err)
			}
			return
		}
		if *providerRemove != "" {
			if *bindings == "" {
				log.Fatal("--provider-remove требует --turn-bindings")
			}
			if err := store.removeAccount(*bindings, *providerRemove); err != nil {
				log.Fatal(err)
			}
			return
		}
		if *issueBinding {
			issued, err := store.issueBindings(*bindings, os.Stdin)
			if err != nil {
				log.Fatal(err)
			}
			if err := json.NewEncoder(os.Stdout).Encode(issued); err != nil {
				log.Fatal(err)
			}
			return
		}
		if *bindings == "" {
			log.Fatal("[TURN] --provider-accounts-dir требует --turn-bindings")
		}
		accountProvider = newAccountBindingProvider(store)
	}
	if *bindings != "" {
		if *noWeb || *adminListen == "" {
			log.Fatal("[TURN] --turn-bindings требует HTTPS admin API")
		}
		if _, err := readBindingRegistry(*bindings); err != nil {
			log.Fatalf("[TURN] %v", err)
		}
	}
	explicitConfigDir := false
	flag.Visit(func(f *flag.Flag) {
		explicitConfigDir = explicitConfigDir || f.Name == "config-dir"
	})
	if *instance != "" {
		if !instanceNamePattern.MatchString(*instance) || !noNAT || *listenRaw != "" {
			log.Fatal("[CONFIG] --instance: имя [a-zA-Z0-9_-], требуется --no-nat, --listen-raw не поддерживается")
		}
		if !explicitConfigDir {
			*configDir = filepath.Join(*configDir, "instances", *instance)
		}
		if *iface == "" {
			*iface = "mrtt1"
		}
		if *tunAddr == "" {
			*tunAddr = "10.66.67.1/24"
		}
	}
	configureNetwork := configureWGNetwork
	if *nativeOnly {
		configureNetwork = configureRawNetwork
	}
	if err := configureNetwork(*iface, *tunAddr); err != nil {
		log.Fatalf("[CONFIG] %v", err)
	}
	if *listenRaw != "" && wgIfaceName == rawIfaceName {
		log.Fatal("[CONFIG] имена WireGuard и raw TUN должны различаться")
	}
	if err := os.MkdirAll(*configDir, 0700); err != nil {
		log.Fatalf("[CONFIG] %v", err)
	}
	configLock, err := lockServerFile(filepath.Join(*configDir, ".server.lock"))
	if err != nil {
		log.Fatalf("[CONFIG] каталог конфигурации занят или недоступен: %v", err)
	}
	defer configLock.Close()
	netNS, err := os.Readlink("/proc/self/ns/net")
	if err != nil {
		log.Fatalf("[CONFIG] network namespace: %v", err)
	}
	lockPrefix := filepath.Join("/run/lock", "qwdtt-"+netNS+"-")
	if !*nativeOnly {
		ifaceLock, err := lockServerFile(lockPrefix + "tun-" + wgIfaceName)
		if err != nil {
			log.Fatalf("[CONFIG] интерфейс %s занят или недоступен: %v", wgIfaceName, err)
		}
		defer ifaceLock.Close()
		if managedWGSubnet.IsValid() {
			subnetLock, err := lockServerFile(lockPrefix + "subnet-" + managedWGSubnet.Masked().Addr().String())
			if err != nil {
				log.Fatalf("[CONFIG] подсеть %s занята или недоступна: %v", managedWGSubnet.Masked(), err)
			}
			defer subnetLock.Close()
		}
	}
	if *listenRaw != "" || *nativeOnly {
		rawLock, err := lockServerFile(lockPrefix + "tun-" + rawIfaceName)
		if err != nil {
			log.Fatalf("[CONFIG] raw-интерфейс %s занят или недоступен: %v", rawIfaceName, err)
		}
		defer rawLock.Close()
	}
	dns = *dnsFlag
	mainPasswordValue, err := loadOptionalSecret(*mainPass, *mainPassFile)
	if err != nil {
		log.Fatalf("[CONFIG] Пароль владельца: %v", err)
	}
	botTokenValue, err := loadOptionalSecret(*botToken, *botTokenFile)
	if err != nil {
		log.Fatalf("[CONFIG] Telegram Bot Token: %v", err)
	}
	if *desired != "" && (!*noWeb || *listenRaw != "" || botTokenValue != "") {
		log.Fatal("[CONFIG] --desired требует --no-web; несовместим с --listen-raw и Telegram-ботом")
	}
	if *routingTemplate != "" && *desired == "" {
		log.Fatal("[CONFIG] --routing-template требует --desired")
	}
	if *desired != "" {
		input, err := os.Stat(*desired)
		if err != nil || !input.Mode().IsRegular() {
			log.Fatal("[CONFIG] --desired должен указывать на существующий обычный файл")
		}
		if database, err := os.Stat(filepath.Join(*configDir, "passwords.json")); err == nil && os.SameFile(input, database) {
			log.Fatal("[CONFIG] --desired и база passwords.json должны быть разными файлами")
		}
	}

	log.SetFlags(log.Ldate | log.Ltime | log.Lmicroseconds)
	log.Println("══════════════════════════════════════════")
	log.Println("   WDTT Server v2 (Multi-User)")
	log.Println("══════════════════════════════════════════")

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	sig := make(chan os.Signal, 2)
	signal.Notify(sig, syscall.SIGTERM, syscall.SIGINT, syscall.SIGHUP)
	var wgDev *device.Device
	defer signal.Stop(sig)

	initDB(*configDir, mainPasswordValue, *adminID, botTokenValue)
	if *bindings != "" {
		if err := migrateBindingKeys(*bindings); err != nil {
			log.Printf("[TURN] Привязки по старым ссылкам не перенесены: %v", err)
		}
	}
	desiredState := desiredFile{path: *desired, templatePath: *routingTemplate}

	// Ключ диагностики (netdiag.go): без него сервер отвечает только на
	// пробы ключом пароля. Не фатально — туннель работает и так.
	if secret, err := loadOrCreateDiagSecret(*configDir); err != nil {
		log.Printf("[DIAG] Ключ диагностики недоступен: %v", err)
	} else if err := serverDiag.configure(secret); err != nil {
		log.Printf("[DIAG] Ключ диагностики: %v", err)
	}
	serverDiag.setPort("dtls", *listen)
	if *listenDirect != "" {
		serverDiag.setPort("direct", *listenDirect)
	}
	if *listenRaw != "" {
		serverDiag.setPort("raw", *listenRaw)
	}

	var keys *wgKeys

	if !noNAT {
		enableBBR()
	} else {
		natType = "настроен оператором"
	}

	if !*nativeOnly {
		keys, err = loadOrGenerateKeys(*configDir)
		if err != nil {
			log.Fatalf("[WG] Ключи: %v", err)
		}
		wgDev, err = startUserspaceWG(keys, *wgPort)
		if err != nil {
			log.Fatalf("[WG] Запуск: %v", err)
		}
		defer wgDev.Close()
		syncPersistedPeersToWG(wgDev)
	}
	globalWgDev = wgDev
	if removed := cleanupExpiredPasswords(wgDev); removed > 0 {
		log.Printf("[DB] Удалено истёкших паролей при старте: %d", removed)
	}
	if *desired != "" {
		if err := desiredState.reload(wgDev); err != nil {
			log.Fatalf("[DESIRED] %v", err)
		}
	}

	go func() {
		var ticks <-chan time.Time
		if *desired != "" {
			ticker := time.NewTicker(3 * time.Second)
			defer ticker.Stop()
			ticks = ticker.C
		}
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticks:
				if err := desiredState.reload(wgDev); err != nil {
					log.Printf("[DESIRED] %v", err)
				}
			case s := <-sig:
				if s == syscall.SIGHUP {
					var err error
					if *desired != "" {
						err = desiredState.reload(wgDev)
					} else {
						err = reloadDB(wgDev)
					}
					if err != nil {
						log.Printf("[ERR] Ошибка перезагрузки паролей: %v", err)
					}
					continue
				}
				cancel()
				dbMutex.Lock()
				flushRawDeviceTrafficLocked()
				saveDB()
				dbMutex.Unlock()
				time.Sleep(2 * time.Second)
				os.Exit(0)
			}
		}
	}()

	go statsLoop(ctx, *configDir)
	expiryInterval := time.Hour
	if *desired != "" {
		expiryInterval = time.Minute
	}
	go expiredPasswordJanitor(ctx, wgDev, expiryInterval)
	go botLoop(botTokenValue, *adminID, wgDev)

	if !*noWeb {
		go func() {
			mux := http.NewServeMux()
			mux.HandleFunc("/api/profile/challenge", handleAPIProfileChallenge)
			mux.HandleFunc("/api/profile/status", handleAPIProfileStatus)
			mux.HandleFunc("/api/profile/unbind", handleAPIProfileUnbind)

			log.Printf("[API] Запуск HTTP API на %s (TCP)...", *listen)
			server := &http.Server{
				Addr:              *listen,
				Handler:           http.MaxBytesHandler(mux, 64<<10),
				ReadHeaderTimeout: 5 * time.Second,
				ReadTimeout:       10 * time.Second,
				WriteTimeout:      10 * time.Second,
				IdleTimeout:       30 * time.Second,
				MaxHeaderBytes:    16 << 10,
			}
			if err := server.ListenAndServe(); err != nil {
				log.Printf("[API] [ERR] Ошибка запуска HTTP API: %v", err)
			}
		}()

		if *adminListen != "" {
			tokenBytes, tokenErr := os.ReadFile(*adminTokenFile)
			if tokenErr != nil || strings.TrimSpace(string(tokenBytes)) == "" {
				log.Fatalf("[ADMIN API] токен: %v", tokenErr)
			}
			if *adminCert == "" || *adminKey == "" {
				log.Fatal("[ADMIN API] нужны -admin-cert и -admin-key")
			}
			setAdminAPIToken(strings.TrimSpace(string(tokenBytes)))
			go func() {
				mux := http.NewServeMux()
				registerAdminAPIRoutes(mux)
				if *bindings != "" {
					mux.HandleFunc("/api/turn-binding", turnBindingHandler(*bindings, accountProvider))
				}
				server := &http.Server{
					Addr:              *adminListen,
					Handler:           http.MaxBytesHandler(mux, 64<<10),
					ReadHeaderTimeout: 5 * time.Second,
					ReadTimeout:       10 * time.Second,
					WriteTimeout:      35 * time.Second,
					IdleTimeout:       30 * time.Second,
					MaxHeaderBytes:    16 << 10,
					TLSConfig: &tls.Config{
						MinVersion: tls.VersionTLS12,
					},
				}
				log.Printf("[ADMIN API] HTTPS на %s", *adminListen)
				if err := server.ListenAndServeTLS(*adminCert, *adminKey); err != nil {
					log.Printf("[ADMIN API] [ERR] %v", err)
				}
			}()
		}
	}

	addr, _ := net.ResolveUDPAddr("udp", *listen)
	cert, certErr := selfsign.GenerateSelfSigned()
	if certErr != nil {
		log.Fatalf("[DTLS] Не удалось создать сертификат: %v", certErr)
	}
	if serverWrapKeys.Count() == 0 && *desired == "" {
		log.Fatalf("[WRAP] нет активных паролей для WRAP")
	}

	wrapListener, err := listenWrapped("dtls", addr, serverWrapKeys)
	if err != nil {
		log.Fatalf("[WRAP] %v", err)
	}

	context.AfterFunc(ctx, func() { wrapListener.Close() })

	wgEndpoint := fmt.Sprintf("127.0.0.1:%d", *wgPort)

	if *nativeOnly {
		log.Printf("   MRTT UDP: %s (DTLS-SRTP / WRAP-SRTP)", *listen)
	} else {
		log.Printf("   DTLS: %s | WG: %s | NAT: %s", *listen, wgEndpoint, natType)
	}
	log.Printf("   WRAP: password HKDF + RTP AEAD | keys: %d", serverWrapKeys.Count())

	var wg sync.WaitGroup

	// Прямой (без DTLS) листенер — тот же RTP-obfs AEAD, но без второго
	// слоя шифрования и без DTLS-хендшейка. Отдельный порт ради обратной
	// совместимости: старые клиенты продолжают ходить через -listen/DTLS,
	// новые — сюда через -notls в go_client. Включается явно оператором.
	if *listenDirect != "" && !*nativeOnly {
		directAddr, err := net.ResolveUDPAddr("udp", *listenDirect)
		if err != nil {
			log.Fatalf("[DIRECT] адрес: %v", err)
		}
		directWrapListener, err := listenWrapped("direct", directAddr, serverWrapKeys)
		if err != nil {
			log.Fatalf("[DIRECT] %v", err)
		}
		context.AfterFunc(ctx, func() { directWrapListener.Close() })
		log.Printf("   DIRECT (no-DTLS): %s", *listenDirect)

		go func() {
			for {
				pc, remoteAddr, acceptErr := directWrapListener.Accept()
				if acceptErr != nil {
					select {
					case <-ctx.Done():
						return
					default:
					}
					continue
				}
				wg.Add(1)
				go func(pc net.PacketConn, addr net.Addr) {
					defer wg.Done()
					c := &directConn{pc: pc, addr: addr}
					defer c.Close()
					handleConn(ctx, c, wgEndpoint, wgDev, keys)
				}(pc, remoteAddr)
			}
		}()
	}

	// Raw-IP (без WireGuard) листенер — свой TUN/NAT/подсеть. Полностью
	// опционально: если флаг не передан, ничего не создаётся и не трогает
	// существующие WG-пути (56000/-listen-direct).
	var router *rawRouter
	if *listenRaw != "" || *nativeOnly {
		router, err = newRawRouter()
		if err != nil {
			log.Fatalf("[RAW] %v", err)
		}
		defer router.file.Close()
		if *instance == "" {
			// Cascade exits route raw clients by their config; a panel instance routes on its own.
			go runExitRules(*configDir)
		}
	}
	if *listenRaw != "" && (!*nativeOnly || *listenRaw != *listen) {
		rawAddr, err := net.ResolveUDPAddr("udp", *listenRaw)
		if err != nil {
			log.Fatalf("[RAW] адрес: %v", err)
		}
		rawWrapListener, err := listenWrapped("raw", rawAddr, serverWrapKeys)
		if err != nil {
			log.Fatalf("[RAW] %v", err)
		}
		context.AfterFunc(ctx, func() { rawWrapListener.Close() })
		log.Printf("   RAW (без WireGuard, без DTLS): %s", *listenRaw)

		go func() {
			for {
				pc, remoteAddr, acceptErr := rawWrapListener.Accept()
				if acceptErr != nil {
					select {
					case <-ctx.Done():
						return
					default:
					}
					continue
				}
				wg.Add(1)
				go func(pc net.PacketConn, addr net.Addr) {
					defer wg.Done()
					c := &directConn{pc: pc, addr: addr}
					defer c.Close()
					handleConnRaw(ctx, c, router)
				}(pc, remoteAddr)
			}
		}()
	}

	log.Println("[SERVER] Готов")
	if *nativeOnly {
		for {
			packet, peer, err := wrapListener.Accept()
			if err != nil {
				if ctx.Err() != nil {
					wg.Wait()
					return
				}
				continue
			}
			wg.Go(func() { nativeConnection(ctx, packet, peer, cert, router) })
		}
	}
	listener, err := dtls.NewListenerWithOptions(wrapListener, dtls.WithCertificates(cert), dtls.WithExtendedMasterSecret(dtls.RequireExtendedMasterSecret), dtls.WithCipherSuites(dtls.TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256), dtls.WithConnectionIDGenerator(dtls.RandomCIDGenerator(8)), dtls.WithMTU(1100))
	if err != nil {
		log.Fatalf("[DTLS] %v", err)
	}
	defer listener.Close()

	for {
		dtlsConn, err := listener.Accept()
		if err != nil {
			select {
			case <-ctx.Done():
				wg.Wait()
				return
			default:
			}
			continue
		}
		wg.Add(1)
		go func(c net.Conn) {
			defer wg.Done()
			defer c.Close()
			handleConn(ctx, c, wgEndpoint, wgDev, keys)
		}(dtlsConn)
	}
}

var instanceNamePattern = regexp.MustCompile(`^[a-zA-Z0-9_-]{1,64}$`)
var ifaceNamePattern = regexp.MustCompile(`^[a-zA-Z0-9_-]{1,15}$`)

// configureRawNetwork applies --iface/--tun-addr to the raw TUN used by --native-only,
// so several panel instances on one host get their own interface and subnet.
func configureRawNetwork(iface, cidr string) error {
	if iface != "" {
		if !ifaceNamePattern.MatchString(iface) {
			return fmt.Errorf("недопустимое имя интерфейса %q", iface)
		}
		rawIfaceName = iface
	}
	if cidr == "" {
		return nil
	}
	prefix, err := netip.ParsePrefix(cidr)
	if err != nil || !prefix.Addr().Is4() || prefix.Bits() < 16 || prefix.Bits() > 24 ||
		prefix.Addr() == prefix.Masked().Addr() || prefix.Addr().As4()[3] == 255 {
		return fmt.Errorf("--tun-addr: нужен адрес хоста IPv4 в подсети от /16 до /24")
	}
	rawServerAddr = prefix.Addr().String()
	rawServerCIDR = prefix.String()
	rawSubnet = prefix.Masked()
	return nil
}

func configureWGNetwork(iface, cidr string) error {
	if iface != "" {
		if !ifaceNamePattern.MatchString(iface) {
			return fmt.Errorf("недопустимое имя интерфейса %q", iface)
		}
		wgIfaceName = iface
	}
	if cidr == "" {
		return nil
	}
	prefix, err := netip.ParsePrefix(cidr)
	if err != nil || !prefix.Addr().Is4() || prefix.Bits() != 24 ||
		prefix.Addr().As4()[3] == 0 || prefix.Addr().As4()[3] == 255 {
		return fmt.Errorf("--tun-addr: нужен адрес хоста IPv4 в подсети /24")
	}
	wgServerCIDR = prefix.String()
	managedWGSubnet = prefix
	return nil
}

func lockServerFile(path string) (*os.File, error) {
	fd, err := unix.Open(path, unix.O_RDWR|unix.O_CREAT|unix.O_CLOEXEC|unix.O_NOFOLLOW, 0600)
	if err != nil {
		return nil, err
	}
	file := os.NewFile(uintptr(fd), path)
	if err := unix.Flock(fd, unix.LOCK_EX|unix.LOCK_NB); err != nil {
		file.Close()
		return nil, err
	}
	return file, nil
}
