package studio.framelut;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

public class LookStoreTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        File dir=Files.createTempDirectory("framelut-store-").toFile();
        File temp=new File(dir,"incoming.part");
        byte[] test=("LUT_3D_SIZE 2\n0 0 0\n0 1 0\n1 0 0\n1 1 0\n"+
            "0 0 1\n0 1 1\n1 0 1\n1 1 1\n").getBytes(StandardCharsets.UTF_8);
        try{
            LookStore store=new LookStore(dir);
            List<Look> batch=new ArrayList<>();
            for(int i=0;i<512;i++){
                Files.write(temp.toPath(),test);
                batch.add(store.install(temp,"LUT-"+i+".CUBE"));
            }
            check(store.cached(batch.get(0))==null&&store.cached(batch.get(511))!=null);
            Files.write(temp.toPath(),test);
            check(store.install(temp,"LUT-0.cube").id.equals("LUT-0 2.cube"));
            Files.write(temp.toPath(),new byte[]{1,2,3});
            try{store.install(temp,"bad.cube");throw new AssertionError("invalid LUT accepted");}
            catch(IOException expected){check(!new File(dir,"bad.cube").exists());}
            LookStore reopened=new LookStore(dir);
            List<Look> items=reopened.list();
            check(items.size()==513);
            for(Look item:items)check(reopened.cached(item)==null);
            for(Look item:items){
                Look table=reopened.resolve(item);
                int[] pixels={0xffff0000};
                table.apply(pixels,1);
                check(pixels[0]==0xff00ff00&&table.cubeSize()==2&&table.cubeRgba().remaining()==32);
            }
            check(reopened.cached(items.get(0))==null);
            check(reopened.resolve(items.get(0)).cubeSize()==2);
            check(reopened.resolve(Look.ORIGINAL)==Look.ORIGINAL);
            System.out.println("PASS: 513 custom LUTs, duplicate name, malformed input, restart, lazy CPU/GPU tables and eviction");
        }finally{
            File[] created=dir.listFiles();
            if(created!=null)for(File file:created)Files.deleteIfExists(file.toPath());
            Files.delete(dir.toPath());
        }
    }
}
