package studio.framelut;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

public final class CameraAccountTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError("Camera profile test failed");}
    private static void reject(byte[] data,SecretKey key){
        try(CameraAccount ignored=CameraAccount.open(data,key)){
            throw new AssertionError("Invalid profile was accepted");
        }catch(GeneralSecurityException|IOException expected){}
    }
    public static void main(String[] args)throws Exception{
        KeyGenerator generator=KeyGenerator.getInstance("AES");
        generator.init(256);
        SecretKey key=generator.generateKey();
        String id="SHA256:exampleKey";
        byte[] input="sample-口令-41".getBytes(StandardCharsets.UTF_8);
        byte[] encrypted;
        try(CameraAccount sample=new CameraAccount("local-test",input,id)){
            encrypted=sample.seal(key);
            check(!Arrays.equals(encrypted,sample.seal(key)));
            try(CameraAccount copy=CameraAccount.open(encrypted,key)){
                check(copy.matches(id)&&!copy.matches("SHA256:other")&&!copy.matches(null));
                check(copy.user.equals(sample.user)&&Arrays.equals(copy.password,input));
            }
        }
        check(Arrays.equals(input,new byte[input.length]));
        reject(encrypted,generator.generateKey());
        reject(Arrays.copyOf(encrypted,5),key);
        encrypted[encrypted.length-1]^=1;
        reject(encrypted,key);
        System.out.println("PASS: saved camera encryption, pinning, wrong key, corruption, credential clearing");
    }
}
