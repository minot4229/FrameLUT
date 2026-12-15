package studio.framelut;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public final class LookPackTest {
    private static final String CUBE="LUT_3D_SIZE 2\n0 0 0\n0 1 0\n1 0 0\n1 1 0\n0 0 1\n0 1 1\n1 0 1\n1 1 1\n";
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    private static void write(ZipOutputStream zip,String name,String body)throws IOException{
        zip.putNextEntry(new ZipEntry(name));zip.write(body.getBytes(StandardCharsets.UTF_8));zip.closeEntry();
    }
    private static void rejected(LookStore store,File archive)throws IOException{
        int before=store.list().size();
        try{new LookPack(store).read(archive);throw new AssertionError("accepted invalid ZIP");}
        catch(IOException expected){check(store.list().size()==before);}
    }
    public static void main(String[] args)throws Exception{
        File dir=Files.createTempDirectory("framelut-pack-").toFile();
        try{
            LookStore store=new LookStore(dir);
            File archive=new File(dir,"test.zip");
            try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(archive))){
                write(out,"examples/Soft, Green.CUBE",CUBE);
                write(out,"__MACOSX/._bad.cube","junk");
                write(out,"broken.cube","invalid");
                write(out,"other/duplicate.cube",CUBE);
                write(out,"Night.cube",CUBE+"# evening\n");
                write(out,"bad-hash.cube",CUBE+"# altered\n");
                write(out,"manifest.csv","\uFEFFfilename,strength,SHA256\r\n\"Soft, Green.CUBE\",40%,\r\nNight.cube,105%,\nbad-hash.cube,99%,bad\n");
            }
            LookPack pack=new LookPack(store);
            pack.read(archive);
            check(pack.saved.size()==2&&pack.duplicates==1&&pack.failures==2);
            check(pack.strengths.size()==1&&pack.strengths.get(pack.saved.get(0))==40);
            check(!new File(dir,"bad-hash.cube").exists()&&!new File(dir,"examples").exists());
            try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(archive))){
                write(out,"safe.cube",CUBE+"# safety\n");
                write(out,"../outside.cube",CUBE);
            }
            rejected(store,archive);
            try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(archive))){
                for(int i=0;i<2049;i++)write(out,i+".cube","");
            }
            rejected(store,archive);
            try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(archive))){write(out,"large.cube",CUBE);}
            byte[] raw=Files.readAllBytes(archive.toPath());
            for(int i=0;i<raw.length-46;i++)if(raw[i]=='P'&&raw[i+1]=='K'&&raw[i+2]==1&&raw[i+3]==2){
                raw[i+27]=17; // central directory claims > 256 MiB expanded
                break;
            }
            Files.write(archive.toPath(),raw);
            rejected(store,archive);
            File park=new File(System.getProperty("framelut.root","."),"luts/park-morning-10.zip");
            LookPack real=new LookPack(store);
            real.read(park);
            int[] expected={50,50,70,60,50,40,30,70,30,100};
            check(real.saved.size()==10&&real.failures+real.duplicates==0);
            for(int i=0;i<10;i++)check(real.strengths.get(real.saved.get(i))==expected[i]);
            LookPack rerun=new LookPack(new LookStore(dir));
            rerun.read(park);
            check(rerun.saved.isEmpty()&&rerun.duplicates==10&&rerun.members.size()==10&&rerun.strengths.size()==10&&store.list().size()==12);
            check(dir.list((d,name)->name.endsWith(".part")).length==0);
            System.out.println("PASS: ZIP safety limits, corrupt entries, deduplication, park CSV strengths and hashes");
        }finally{
            File[] files=dir.listFiles();
            if(files!=null)for(File f:files)Files.deleteIfExists(f.toPath());
            Files.delete(dir.toPath());
        }
    }
}
