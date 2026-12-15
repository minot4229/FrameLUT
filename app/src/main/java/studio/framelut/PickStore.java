package studio.framelut;

import java.io.*;
import java.nio.file.Files;
import java.util.*;

/** Each saved version is independent of both the recent-photo cache and the LUT library. */
final class PickStore {
    private final File root;
    PickStore(File filesDir){root=new File(filesDir,"picks");}

    static final class Pick {
        final File folder,source;
        final String name,id,look;
        final int amount;
        final long added;

        Pick(File folder)throws IOException{
            this.folder=folder;
            source=new File(folder,"source");
            try(DataInputStream in=new DataInputStream(new FileInputStream(new File(folder,"recipe")))){
                if(in.readInt()!=1)throw new IOException("暂不支持此版本");
                added=in.readLong();name=in.readUTF();id=in.readUTF();look=in.readUTF();amount=in.readUnsignedByte();
                if(amount>100||!source.isFile())throw new IOException("照片或调色信息不完整");
            }
        }
        long bytes(){return source.length()+new File(folder,"look.cube").length()+new File(folder,"recipe").length();}
        String grade(){return id.equals(Look.ORIGINAL.id)?look:look+" · "+amount+"%";}
        Look resolve()throws IOException{
            if(id.equals(Look.ORIGINAL.id))return Look.ORIGINAL;
            if(id.matches("p[0-3]"))return Look.preset(id.charAt(1)-'0');
            return Look.read(id,look,new FileInputStream(new File(folder,"look.cube")));
        }
        boolean remove(){return erase(folder);}
    }

    void keep(File source,String name,Look look,int amount)throws IOException{
        if(amount<0||amount>100)throw new IOException("强度无效");
        if(!root.isDirectory()&&!root.mkdirs())throw new IOException("存储不可用");
        String key=UUID.randomUUID().toString();
        File stage=new File(root,".part-"+key);
        if(!stage.mkdir())throw new IOException("无法创建本机副本");
        try{
            Files.copy(source.toPath(),new File(stage,"source").toPath());
            if(look.source!=null)Files.copy(look.source.toPath(),new File(stage,"look.cube").toPath());
            else if(!look.id.equals(Look.ORIGINAL.id)&&!look.id.matches("p[0-3]"))
                throw new IOException("缺少色表源文件");
            try(DataOutputStream out=new DataOutputStream(new FileOutputStream(new File(stage,"recipe")))){
                out.writeInt(1);out.writeLong(System.currentTimeMillis());out.writeUTF(name);
                out.writeUTF(look.id);out.writeUTF(look.name);out.writeByte(amount);
            }
            // Publish all three files in one rename, even if the same photo is kept twice.
            if(!stage.renameTo(new File(root,key)))throw new IOException("无法保存本机副本");
        }finally{if(stage.exists())erase(stage);}
    }

    List<Pick> list(){
        List<Pick> result=new ArrayList<>();
        File[] dirs=root.listFiles();
        if(dirs==null)return result;
        for(File dir:dirs){
            if(dir.getName().startsWith(".part-")){
                if(dir.lastModified()<System.currentTimeMillis()-3600000)erase(dir);
                continue;
            }
            try{result.add(new Pick(dir));}catch(IOException ignored){}
        }
        result.sort((x,y)->Long.compare(y.added,x.added));
        return result;
    }
    private static boolean erase(File folder){
        for(String name:new String[]{"source","look.cube","recipe"}){
            File f=new File(folder,name);
            if(f.exists()&&!f.delete())return false;
        }
        return folder.delete();
    }
}
