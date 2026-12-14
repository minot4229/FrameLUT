package studio.framelut;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** One verified profile. No address or Wi-Fi network name is used as an identity. */
final class CameraAccount implements AutoCloseable {
    private static final byte[] CONTEXT="studio.framelut/camera-login/1".getBytes(StandardCharsets.US_ASCII);
    private static final int IV=12;
    final String user, fingerprint;
    final byte[] password;
    CameraAccount(String user, byte[] password, String fingerprint){
        this.user=user;this.password=password;this.fingerprint=fingerprint;
    }
    boolean matches(String shown){
        return fingerprint!=null&&!fingerprint.isEmpty()&&fingerprint.equals(shown);
    }
    byte[] seal(SecretKey key)throws GeneralSecurityException,IOException{
        byte[] name=user.getBytes(StandardCharsets.UTF_8),id=fingerprint.getBytes(StandardCharsets.US_ASCII);
        if(name.length<1||name.length>1024||id.length<1||id.length>256||password.length<1||password.length>1024)
            throw new IOException("Invalid account");
        byte[] plain=ByteBuffer.allocate(8+name.length+id.length+password.length)
                .putInt(name.length).put(name).putInt(id.length).put(id).put(password).array();
        try{
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key);
            cipher.updateAAD(CONTEXT);
            byte[] nonce=cipher.getIV();
            if(nonce==null||nonce.length!=IV)throw new GeneralSecurityException("Invalid IV");
            byte[] encrypted=cipher.doFinal(plain);
            return ByteBuffer.allocate(IV+encrypted.length).put(nonce).put(encrypted).array();
        }finally{Arrays.fill(plain,(byte)0);}
    }
    static CameraAccount open(byte[] saved,SecretKey key)throws GeneralSecurityException,IOException{
        if(saved.length<IV+16+11||saved.length>4096)throw new IOException("Invalid profile");
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,saved,0,IV));
        cipher.updateAAD(CONTEXT);
        byte[] plain=cipher.doFinal(saved,IV,saved.length-IV);
        try{
            ByteBuffer data=ByteBuffer.wrap(plain);
            int n=data.getInt();
            if(n<1||n>1024||n>data.remaining()-6)throw new IOException("Invalid user");
            String user=new String(plain,data.position(),n,StandardCharsets.UTF_8);
            data.position(data.position()+n);
            int m=data.getInt();
            if(m<1||m>256||m>=data.remaining()||data.remaining()-m>1024)throw new IOException("Invalid host");
            String id=new String(plain,data.position(),m,StandardCharsets.US_ASCII);
            return new CameraAccount(user,Arrays.copyOfRange(plain,data.position()+m,plain.length),id);
        }finally{Arrays.fill(plain,(byte)0);}
    }
    @Override public void close(){Arrays.fill(password,(byte)0);}
}
