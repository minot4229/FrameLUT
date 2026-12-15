package studio.framelut;

import java.io.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.zip.*;

/** One import job, running on the same worker as standalone .cube imports. */
final class LookPack {
    static final long ZIP_LIMIT=128L*1024*1024;
    private static final long EXPANDED_LIMIT=256L*1024*1024;
    private static final int ENTRY_LIMIT=2048, CSV_LIMIT=512*1024;
    private final LookStore store;
    private final byte[] buffer=new byte[32768];
    final List<Look> saved=new ArrayList<>();
    final List<Look> members=new ArrayList<>(); // includes earlier installs when resuming a bundled pack
    final Map<Look,Integer> strengths=new LinkedHashMap<>();
    int duplicates,failures;
    private String error;

    LookPack(LookStore store){this.store=store;}

    void failed(String message){failures++;if(error==null)error=message;}
    String summary(){
        if(saved.isEmpty()&&duplicates==0)return error==null?"未选择 LUT":error;
        if(saved.size()==1&&failures+duplicates==0)return "已导入 LUT 库 · "+saved.get(0).name;
        return "已导入 "+saved.size()+" 个 LUT"+(duplicates>0?"，跳过重复 "+duplicates+" 个":"")
                +(failures>0?"，失败 "+failures+" 个 · "+error:"");
    }

    void read(File archive)throws IOException{
        if(archive.length()>ZIP_LIMIT)throw new IOException("ZIP 超过 128 MiB");
        try(ZipFile zip=new ZipFile(archive)){
            if(zip.size()>ENTRY_LIMIT)throw new IOException("压缩包项目超过 "+ENTRY_LIMIT+" 个");
            List<ZipEntry> cubes=new ArrayList<>();
            ZipEntry manifest=null;
            long expanded=0;
            Set<String> paths=new HashSet<>();
            for(Enumeration<? extends ZipEntry> it=zip.entries();it.hasMoreElements();){
                ZipEntry e=it.nextElement();
                String path=e.getName().replace('\\','/');
                if(path.startsWith("/")||Arrays.asList(path.split("/")).contains("..")||!paths.add(path))
                    throw new IOException("压缩包包含无效或重复路径");
                if(e.getSize()<0||e.getSize()>EXPANDED_LIMIT-expanded)throw new IOException("ZIP 解压后超过 256 MiB");
                expanded+=e.getSize();
                if(e.isDirectory()||path.startsWith("__MACOSX/"))continue;
                String leaf=leaf(path);
                if(leaf.startsWith("."))continue;
                if(leaf.toLowerCase(Locale.ROOT).endsWith(".cube"))cubes.add(e);
                else if(manifest==null&&(leaf.equals("清单.csv")||leaf.equalsIgnoreCase("manifest.csv")))manifest=e;
            }
            if(cubes.isEmpty())throw new IOException("ZIP 中没有 .cube 色表");
            Map<String,Hint> hints=new HashMap<>();
            if(manifest!=null&&manifest.getSize()<=CSV_LIMIT){
                ByteArrayOutputStream csv=new ByteArrayOutputStream();
                extract(zip,manifest,csv);
                hints=readHints(csv.toByteArray());
            }
            // Hash existing files only when a candidate has exactly the same length.
            Map<Long,List<Look>> bySize=new HashMap<>();
            for(Look l:store.list())bySize.computeIfAbsent(l.source.length(),n->new ArrayList<>()).add(l);
            Map<String,Look> hashes=new HashMap<>();
            for(ZipEntry e:cubes){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                if(e.getSize()>LookStore.FILE_LIMIT){failed("单个 LUT 超过 24 MiB");continue;}
                String name=leaf(e.getName());
                File temp=store.stagingFile();
                try{
                    try(OutputStream out=new FileOutputStream(temp)){extract(zip,e,out);}
                    String hash=digest(temp);
                    Hint hint=hints.get(name);
                    if(hint!=null&&hint.hash!=null&&!hash.equalsIgnoreCase(hint.hash))
                        throw new IOException("清单校验失败 · "+name);
                    List<Look> matches=bySize.remove(temp.length());
                    if(matches!=null)for(Look old:matches)if(old.source.isFile())hashes.put(digest(old.source),old);
                    Look l=hashes.get(hash);
                    if(l==null){
                        l=store.install(temp,name);
                        saved.add(l);
                        hashes.put(hash,l);
                    }else duplicates++;
                    members.add(l);
                    if(hint!=null&&hint.strength!=null)strengths.put(l,hint.strength);
                }catch(IOException bad){failed(bad.getMessage());}
                finally{if(temp.exists())temp.delete();}
            }
        }catch(ZipException invalid){throw new IOException("无法读取 ZIP 色表包",invalid);}
    }
    private static String leaf(String path){
        return path.substring(Math.max(path.lastIndexOf('/'),path.lastIndexOf('\\'))+1);
    }
    // Never create a path from the archive. Check actual decoded bytes as well as the directory.
    private void extract(ZipFile zip,ZipEntry entry,OutputStream out)throws IOException{
        CRC32 crc=new CRC32();
        long count=0;
        try(InputStream in=zip.getInputStream(entry)){
            for(int n;(n=in.read(buffer))!=-1;){
                if((count+=n)>entry.getSize())throw new IOException("ZIP 文件大小不符");
                crc.update(buffer,0,n);
                out.write(buffer,0,n);
            }
        }
        if(count!=entry.getSize()||crc.getValue()!=entry.getCrc())throw new IOException("ZIP 校验失败");
    }
    private String digest(File file)throws IOException{
        MessageDigest sha;
        try{sha=MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
        try(InputStream in=new FileInputStream(file)){
            for(int n;(n=in.read(buffer))!=-1;)sha.update(buffer,0,n);
        }
        return String.format(Locale.ROOT,"%064x",new BigInteger(1,sha.digest()));
    }
    private static final class Hint {Integer strength;String hash;}
    // The supplied park pack uses UTF-8 and Chinese headers. Extra columns are optional.
    private static Map<String,Hint> readHints(byte[] csv)throws IOException{
        Map<String,Hint> hints=new HashMap<>();
        try(BufferedReader reader=new BufferedReader(new InputStreamReader(new ByteArrayInputStream(csv),StandardCharsets.UTF_8))){
            String first=reader.readLine();
            if(first==null||first.length()>4096)return hints;
            List<String> columns=fields(first.replace("\uFEFF","").toLowerCase(Locale.ROOT));
            int file=Math.max(columns.indexOf("文件名"),columns.indexOf("filename"));
            int amount=Math.max(columns.indexOf("建议强度"),columns.indexOf("strength"));
            int hash=columns.indexOf("sha256");
            if(file<0)return hints;
            String line;
            while((line=reader.readLine())!=null){
                if(line.length()>4096)continue;
                List<String> values=fields(line);
                if(file>=values.size())continue;
                Hint hint=new Hint();
                if(amount>=0&&amount<values.size()){
                    String s=values.get(amount);
                    if(s.endsWith("%"))s=s.substring(0,s.length()-1).trim();
                    if(s.matches("[0-9]{1,3}")&&Integer.parseInt(s)<=100)hint.strength=Integer.parseInt(s);
                }
                if(hash>=0&&hash<values.size()&&!values.get(hash).isEmpty())hint.hash=values.get(hash);
                hints.put(leaf(values.get(file)),hint);
            }
        }
        return hints;
    }
    private static List<String> fields(String line){
        List<String> row=new ArrayList<>();
        StringBuilder value=new StringBuilder();
        boolean quoted=false;
        for(int i=0;i<line.length();i++){
            char c=line.charAt(i);
            if(c=='"'){
                if(quoted&&i+1<line.length()&&line.charAt(i+1)=='"'){value.append('"');i++;}
                else quoted=!quoted;
            }else if(c==','&&!quoted){row.add(value.toString().trim());value.setLength(0);}
            else value.append(c);
        }
        if(quoted)return Collections.emptyList();
        row.add(value.toString().trim());
        return row;
    }
}
