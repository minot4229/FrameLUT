package studio.framelut;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/** Only the encrypted blob goes in preferences. Key material stays in Android Keystore. */
final class SavedCamera {
    private static final String STORE="AndroidKeyStore", ALIAS="studio.framelut.camera.v1", FIELD="camera_account_v1";
    private final SharedPreferences prefs;
    SavedCamera(SharedPreferences prefs){this.prefs=prefs;}
    boolean exists(){return prefs.contains(FIELD);}
    private KeyStore store()throws GeneralSecurityException,IOException{
        KeyStore keys=KeyStore.getInstance(STORE);
        keys.load(null);
        return keys;
    }
    private SecretKey key(boolean create)throws GeneralSecurityException,IOException{
        SecretKey current=(SecretKey)store().getKey(ALIAS,null);
        if(current!=null)return current;
        if(!create)throw new GeneralSecurityException("Missing profile key");
        KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,STORE);
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
        return generator.generateKey();
    }
    synchronized void save(CameraAccount account)throws IOException{
        try{
            byte[] encrypted=account.seal(key(true));
            if(!prefs.edit().putString(FIELD,Base64.encodeToString(encrypted,Base64.NO_WRAP)).commit())
                throw new IOException("Save failed");
        }catch(GeneralSecurityException|RuntimeException e){throw new IOException("Save failed");}
    }
    synchronized CameraAccount load()throws IOException{
        try{
            byte[] encoded=Base64.decode(prefs.getString(FIELD,""),Base64.NO_WRAP);
            return CameraAccount.open(encoded,key(false));
        }catch(GeneralSecurityException|IOException|RuntimeException e){
            throw new IOException("无法解锁已保存的账号，请忘记相机后重新输入");
        }
    }
    synchronized boolean forget(){
        boolean removed=prefs.edit().remove(FIELD).commit();
        try{store().deleteEntry(ALIAS);return removed;}
        catch(GeneralSecurityException|IOException|RuntimeException e){return false;}
    }
}
