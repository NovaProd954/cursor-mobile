package com.nova.cursor

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date

/**
 * The app's own ADB client (wireless debugging): pairs once, then connects to the device's adbd.
 * The key pair stays in the app's private storage.
 */
class AppAdb private constructor(ctx: Context) : AbsAdbConnectionManager() {
    private val creds: Pair<PrivateKey, Certificate> = loadOrCreate(ctx)

    init {
        setApi(Build.VERSION.SDK_INT)
    }

    override fun getPrivateKey(): PrivateKey = creds.first
    override fun getCertificate(): Certificate = creds.second
    override fun getDeviceName(): String = "HybridCursor"

    companion object {
        @Volatile private var instance: AppAdb? = null

        fun get(ctx: Context): AppAdb =
            instance ?: synchronized(this) {
                instance ?: AppAdb(ctx.applicationContext).also { instance = it }
            }

        private fun loadOrCreate(ctx: Context): Pair<PrivateKey, Certificate> {
            val keyFile = File(ctx.filesDir, "adb_key.pk8")
            val certFile = File(ctx.filesDir, "adb_cert.der")
            try {
                if (keyFile.exists() && certFile.exists()) {
                    val key = KeyFactory.getInstance("RSA")
                        .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                    val cert = CertificateFactory.getInstance("X.509")
                        .generateCertificate(certFile.readBytes().inputStream())
                    return Pair(key, cert)
                }
            } catch (_: Throwable) {
                // fall through and make a new pair
            }

            val gen = KeyPairGenerator.getInstance("RSA")
            gen.initialize(2048)
            val kp = gen.generateKeyPair()
            val now = System.currentTimeMillis()
            val name = X500Name("CN=HybridCursor")
            val holder = JcaX509v3CertificateBuilder(
                name,
                BigInteger.valueOf(now),
                Date(now - 24L * 3600 * 1000),
                Date(now + 3650L * 24 * 3600 * 1000),
                name,
                kp.public
            ).build(JcaContentSignerBuilder("SHA512withRSA").build(kp.private))
            val cert = JcaX509CertificateConverter().getCertificate(holder)

            keyFile.writeBytes(kp.private.encoded)
            certFile.writeBytes(cert.encoded)
            return Pair(kp.private, cert)
        }
    }
}
