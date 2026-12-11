package com.idm.test.engine.expr;

import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.result.SecretValues;
import com.idm.test.engine.spi.Message;
import org.mozilla.javascript.BaseFunction;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ScriptRuntime;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.Undefined;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * {@code encrypt(keyName, text)} (ITF-78): AES/GCM/NoPadding with a fresh random nonce and no
 * additional authenticated data, returning {@code Base64(nonce ‖ ciphertext ‖ tag)}. Defined into
 * each evaluation's scope like the list helpers, so no Java object reaches the expression. The text
 * and the result are added to the run's {@link SecretValues}, so both are masked wherever they
 * appear; the key never leaves this class.
 */
final class EncryptHelper {

    static final String NAME = "encrypt";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final EncryptionKeys keys;
    private final SecretValues secrets;
    private Message failure;

    private EncryptHelper(EncryptionKeys keys, SecretValues secrets) {
        this.keys = keys;
        this.secrets = secrets;
    }

    static EncryptHelper defineIn(Context cx, Scriptable scope, EncryptionKeys keys, SecretValues secrets) {
        EncryptHelper helper = new EncryptHelper(keys, secrets);
        BaseFunction function = new BaseFunction() {
            @Override
            public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                return helper.encrypt(args);
            }

            @Override
            public String getFunctionName() {
                return NAME;
            }

            @Override
            public int getArity() {
                return 2;
            }

            @Override
            public int getLength() {
                return 2;
            }
        };
        ScriptRuntime.setFunctionProtoAndParent(function, cx, scope);
        ScriptableObject.defineProperty(scope, NAME, function, ScriptableObject.DONTENUM);
        return helper;
    }

    /** The last error this helper raised, by key, or null. */
    Message failure() {
        return failure;
    }

    private String encrypt(Object[] args) {
        if (args.length != 2) {
            throw error(Message.of("engine.expr.encrypt.arguments", args.length));
        }
        String name = ScriptRuntime.toString(args[0]);
        if (args[1] == null || args[1] == Undefined.instance) {
            throw error(Message.of("engine.expr.encrypt.noText", name));
        }
        // A secret before anything else can fail, so no later message can carry it unmasked.
        String text = ScriptRuntime.toString(args[1]);
        secrets.add(text);
        EncryptionKeys.Key key = keys.get(name).orElseThrow(() ->
                error(Message.of("engine.expr.encrypt.unknownKey", name, keys.names())));
        byte[] nonce = new byte[key.nonceLength()];
        RANDOM.nextBytes(nonce);
        byte[] sealed;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key.key(), "AES"),
                    new GCMParameterSpec(key.tagBits(), nonce));
            sealed = cipher.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            // The JDK's own text names the algorithm or a length, never the key or the text.
            throw error(Message.of("engine.expr.encrypt.failed", name, e.getClass().getSimpleName()));
        }
        byte[] out = new byte[nonce.length + sealed.length];
        System.arraycopy(nonce, 0, out, 0, nonce.length);
        System.arraycopy(sealed, 0, out, nonce.length, sealed.length);
        String result = Base64.getEncoder().encodeToString(out);
        secrets.add(result);
        return result;
    }

    private RuntimeException error(Message problem) {
        failure = problem;
        return ScriptRuntime.constructError("Error", Messages.english(problem));
    }
}
