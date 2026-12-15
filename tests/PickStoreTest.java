package studio.framelut;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

public final class PickStoreTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        File dir=Files.createTempDirectory("framelut-picks-").toFile();
        File photo=new File(dir,"image.jpg"),cube=new File(dir,"肖像.cube");
        byte[] source={(byte)255,(byte)216,1,2,3,(byte)255,(byte)217};
        byte[] table=("LUT_3D_SIZE 2\n0 0 0\n0 1 0\n1 0 0\n1 1 0\n"+
                "0 0 1\n0 1 1\n1 0 1\n1 1 1\n").getBytes(StandardCharsets.UTF_8);
        File picks=new File(dir,"picks");
        try{
            PickStore store=new PickStore(dir);
            check(store.list().isEmpty());
            Files.write(photo.toPath(),source);
            Files.write(cube.toPath(),table);
            Look custom=new Look(cube);
            store.keep(photo,"photo.jpg",custom,37);
            store.keep(photo,"photo.jpg",Look.preset(2),100);
            store.keep(photo,"photo.jpg",Look.ORIGINAL,0);
            // Failed writes leave no half-published copies. A deleted LUT cannot affect old picks.
            Files.delete(cube.toPath());
            try{store.keep(photo,"photo.jpg",custom,37);throw new AssertionError("missing cube");}
            catch(IOException expected){check(picks.list().length==3);}
            Files.delete(photo.toPath());
            try{store.keep(photo,"photo.jpg",Look.ORIGINAL,0);throw new AssertionError("missing image");}
            catch(IOException expected){check(picks.list().length==3);}
            List<PickStore.Pick> saved=new PickStore(dir).list();
            check(saved.size()==3);
            Set<String> seen=new HashSet<>();
            for(PickStore.Pick pick:saved){
                check(pick.name.equals("photo.jpg")&&seen.add(pick.id));
                check(Arrays.equals(Files.readAllBytes(pick.source.toPath()),source));
                if(pick.id.equals(custom.id)){
                    check(pick.amount==37&&pick.look.equals("肖像")&&pick.bytes()>table.length);
                    int[] pixel={0xffff0000};
                    pick.resolve().apply(pixel,1);
                    check(pixel[0]==0xff00ff00);
                }else if(pick.id.equals("p2"))check(pick.amount==100&&pick.resolve().id.equals("p2"));
                else check(pick.resolve()==Look.ORIGINAL&&pick.amount==0);
                check(pick.remove()&&store.list().size()==3-seen.size());
            }
            check(store.list().isEmpty());
            System.out.println("PASS: saved versions retain bytes, LUT and intensity after eviction, restart, partial writes and removal");
        }finally{
            for(PickStore.Pick pick:new PickStore(dir).list())pick.remove();
            for(File f:new File[]{photo,cube,picks,dir})Files.deleteIfExists(f.toPath());
        }
    }
}
