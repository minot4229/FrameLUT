package studio.framelut;

import java.io.*;
import java.util.*;

/** Files are the catalogue. Only recently used, fully parsed cubes live in memory. */
final class LookStore {
    static final long FILE_LIMIT=24L*1024*1024;
    private final File directory;
    private final Map<Look,Look> tables=new LinkedHashMap<Look,Look>(16,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<Look,Look> eldest){
            return size()>8;
        }
    };
    LookStore(File directory){this.directory=directory;}

    File stagingFile()throws IOException{return File.createTempFile("look-",".part",directory);}

    List<Look> list(){
        List<Look> items=new ArrayList<>();
        File[] files=directory.listFiles((dir,name)->name.endsWith(".cube"));
        if(files!=null){
            Arrays.sort(files);
            for(File file:files)if(file.isFile())items.add(new Look(file));
        }
        return items;
    }
    synchronized Look cached(Look item){return item.source==null?item:tables.get(item);}
    synchronized void drop(Look item){tables.remove(item);}
    private synchronized Look remember(Look item,Look decoded){
        tables.put(item,decoded);
        return decoded;
    }
    Look resolve(Look item)throws IOException{
        Look ready=cached(item);
        if(ready!=null)return ready;
        return remember(item,Look.read(item.id,item.name,new FileInputStream(item.source)));
    }
    // Only expose validated files. Writes are serialised by the import worker.
    Look install(File temp,String name)throws IOException{
        if(!name.toLowerCase(Locale.ROOT).endsWith(".cube"))throw new IOException("请选用 .cube 文件");
        if(temp.length()>FILE_LIMIT)throw new IOException("LUT 文件过大");
        String base=name.substring(0,name.length()-5).replaceAll("[^\\p{L}\\p{Nd}_ .-]","_").trim();
        if(base.isEmpty())base="Custom";
        if(base.codePointCount(0,base.length())>50)base=base.substring(0,base.offsetByCodePoints(0,50));
        File dst=new File(directory,base+".cube");
        for(int i=2;dst.exists();i++)dst=new File(directory,base+" "+i+".cube");
        String id=dst.getName();
        Look decoded=Look.read(id,id.substring(0,id.length()-5),new FileInputStream(temp));
        if(!temp.renameTo(dst))throw new IOException("保存 LUT 失败");
        Look item=new Look(dst);
        remember(item,decoded);
        return item;
    }
}
