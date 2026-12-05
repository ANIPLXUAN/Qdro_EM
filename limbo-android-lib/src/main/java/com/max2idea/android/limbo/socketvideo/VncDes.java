package com.max2idea.android.limbo.socketvideo;

import java.security.GeneralSecurityException;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * RFB VNC Authentication 的挑战-应答。
 *
 * <p>流程：服务端发 16 字节 challenge，客户端用「8 字节密码」作为 DES key，
 * 对 challenge 做 DES-ECB 加密，把 16 字节密文发回去。
 *
 * <p>这里直接复用平台自带的 {@code javax.crypto} DES 实现，而不是自己抄一份
 * 置换表——RFB 认证对错误零容错，标准实现最稳。
 */
final class VncDes {

    private VncDes() {
    }

    /**
     * @param password  已截断到最多 8 个字符的密码（不足 8 位补 0）
     * @param challenge 16 字节服务端挑战
     * @return 16 字节应答
     */
    static byte[] challengeResponse(String password, byte[] challenge) throws GeneralSecurityException {
        return ChallengeResponse.compute(password, challenge);
    }

    /**
     * 单独抽出来，方便在单元测试/命令行里校验。
     */
    static final class ChallengeResponse {

        static byte[] compute(String password, byte[] challenge) throws GeneralSecurityException {
            if (challenge == null || challenge.length != 16) {
                throw new IllegalArgumentException("challenge 必须是 16 字节");
            }
            byte[] key = toDesKey(password);
            Cipher cipher = Cipher.getInstance("DES/ECB/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "DES"));
            return cipher.doFinal(challenge);
        }

        /**
         * 把密码转成 8 字节 DES key。
         *
         * <p>老式 VNC 约定的「位反转」：普通密码字节第 7 位进 DES key 第 0 位，
         * 也就是把每个字符的 bit7..bit0 倒过来写进 key 的 bit0..bit7。
         */
        private static byte[] toDesKey(String password) {
            byte[] key = new byte[8];
            for (int i = 0; i < 8; i++) {
                char c = i < password.length() ? password.charAt(i) : 0;
                int rev = 0;
                for (int b = 0; b < 8; b++) {
                    if ((c & (1 << b)) != 0) {
                        rev |= 1 << (7 - b);
                    }
                }
                key[i] = (byte) rev;
            }
            return key;
        }
    }
}
