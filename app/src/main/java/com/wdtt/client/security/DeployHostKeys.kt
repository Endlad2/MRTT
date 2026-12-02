package com.wdtt.client

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.UserInfo
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class DeployHostKeys(context: Context) : HostKeyRepository {
    private val trust = context.applicationContext.getSharedPreferences("deploy_ssh_hosts", Context.MODE_PRIVATE)

    override fun check(host: String, key: ByteArray): Int {
        val digest = MessageDigest.getInstance("SHA-256").digest(key)
        val fingerprint = "SHA256:" + Base64.encodeToString(digest, Base64.NO_PADDING or Base64.NO_WRAP)
        trust.getString(host, null)?.let { stored ->
            return if (stored == fingerprint) HostKeyRepository.OK else HostKeyRepository.CHANGED
        }
        if (!confirm(host, fingerprint)) return HostKeyRepository.NOT_INCLUDED
        return synchronized(pinLock) {
            when (trust.getString(host, null)) {
                fingerprint -> HostKeyRepository.OK
                null -> if (trust.edit().putString(host, fingerprint).commit()) {
                    HostKeyRepository.OK
                } else {
                    HostKeyRepository.NOT_INCLUDED
                }
                else -> HostKeyRepository.CHANGED
            }
        }
    }

    override fun add(hostkey: HostKey?, userinfo: UserInfo?) = Unit
    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
    override fun getKnownHostsRepositoryID(): String = "MRTT deploy"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()

    private fun confirm(host: String, fingerprint: String): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return false

        val handler = Handler(Looper.getMainLooper())
        val approved = AtomicBoolean(false)
        val finished = CountDownLatch(1)
        var dialog: AlertDialog? = null
        handler.post {
            val activity = MainActivity.currentActivity
            if (activity == null || activity.isFinishing || activity.isDestroyed) {
                finished.countDown()
            } else {
                dialog = AlertDialog.Builder(activity)
                    .setTitle("Проверить ключ SSH")
                    .setMessage("$host\n\n$fingerprint\n\nСверьте отпечаток с сервером перед подключением.")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Доверять") { _, _ -> approved.set(true) }
                    .setOnDismissListener { finished.countDown() }
                    .show()
            }
        }
        return try {
            finished.await(45, TimeUnit.SECONDS) && approved.get()
        } finally {
            handler.post { dialog?.dismiss() }
        }
    }

    private companion object {
        val pinLock = Any()
    }
}
