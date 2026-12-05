package mobile.trading

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import core.DemoProtocol
import core.RsaRequestSignature
import java.security.KeyStore
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.util.Base64

/** Reference-only token: existing HMAC storage validates printable ASCII, so it cannot collide.
 * The RSA private key stays in AndroidKeyStore; its bytes are never read or serialized.
 */
internal object BinanceSigning{
    const val RSA_REFERENCE="\u0000TC-LIVE-RSA-KEYSTORE-V1"
    private const val ALIAS="trading-core-live-rsa-v1"
    private fun store()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
    fun hasRsa()=store().containsAlias(ALIAS)
    @Synchronized fun publicPem():String{
        if(!hasRsa()){
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA,"AndroidKeyStore").apply{
                initialize(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                    .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1).build())
            }.generateKeyPair()
        }
        val key=checkNotNull(store().getCertificate(ALIAS)).publicKey
        check(key.algorithm=="RSA")
        val b64=Base64.getMimeEncoder(64,byteArrayOf(10)).encodeToString(key.encoded)
        return "-----BEGIN PUBLIC KEY-----\n"+b64+"\n-----END PUBLIC KEY-----"
    }
    fun signature(secret:ByteArray,query:String):String{
        if(!secret.contentEquals(RSA_REFERENCE.toByteArray(Charsets.UTF_8)))return DemoProtocol.hmac(secret,query)
        val key=store().getKey(ALIAS,null) as? PrivateKey?:error("Закрытый RSA ключ отсутствует. Создайте новый ключ Binance.")
        return RsaRequestSignature.sign(key,query)
    }
    fun error(environment:String,http:Int,code:Int,path:String):String{
        val base=environment+" HTTP "+http+" · Binance "+code+" · "+path
        return when(code){
            -2015->base+" · API доступ отклонён: проверьте ключ, разрешения Futures и IP-ограничения в Binance."
            -1022->base+" · Binance отклонила подпись: проверьте тип API ключа и соответствие зарегистрированного публичного ключа."
            -1021->base+" · Время запроса вне допустимого окна."
            else->base
        }
    }
}
