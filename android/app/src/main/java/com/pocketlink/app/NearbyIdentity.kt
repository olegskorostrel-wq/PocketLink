package com.pocketlink.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.SSLContext

internal object NearbyIdentity {
    @Synchronized fun context(): Pair<SSLContext,String> {
        val alias="pocketlink-nearby-ec-v2"
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        if(!store.containsAlias(alias)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    // Conscrypt hashes the handshake itself and asks the keystore for NONEwithECDSA.
                    .setDigests(KeyProperties.DIGEST_NONE,KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512)
                    .setCertificateSubject(javax.security.auth.x500.X500Principal("CN=PocketLink Nearby"))
                    .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
                    .setCertificateNotBefore(Date(System.currentTimeMillis()-86400000L))
                    .setCertificateNotAfter(Date(System.currentTimeMillis()+10L*365*86400000L)).build())
                generateKeyPair()
            }
        }
        // Select this feature's key explicitly; unrelated keystore aliases must never be chosen.
        val manager=object:javax.net.ssl.X509ExtendedKeyManager(){
            override fun getPrivateKey(value:String?)=if(value==alias)store.getKey(alias,null) as PrivateKey else null
            override fun getCertificateChain(value:String?)=if(value==alias)store.getCertificateChain(alias).map{it as X509Certificate}.toTypedArray() else null
            override fun getServerAliases(type:String?,issuers:Array<out java.security.Principal>?)=if(type=="EC")arrayOf(alias)else null
            override fun chooseServerAlias(type:String?,issuers:Array<out java.security.Principal>?,socket:java.net.Socket?)=if(type=="EC")alias else null
            override fun chooseEngineServerAlias(type:String?,issuers:Array<out java.security.Principal>?,engine:javax.net.ssl.SSLEngine?)=if(type=="EC")alias else null
            override fun getClientAliases(type:String?,issuers:Array<out java.security.Principal>?)=null
            override fun chooseClientAlias(types:Array<out String>?,issuers:Array<out java.security.Principal>?,socket:java.net.Socket?)=null
        }
        val context=SSLContext.getInstance("TLS").apply{init(arrayOf(manager),null,null)}
        val fingerprint=MessageDigest.getInstance("SHA-256").digest(store.getCertificate(alias).encoded).joinToString(""){"%02x".format(it.toInt() and 255)}
        return context to fingerprint
    }
}
