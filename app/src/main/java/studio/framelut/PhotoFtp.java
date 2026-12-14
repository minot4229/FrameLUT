package studio.framelut;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** A deliberately small, write-only passive FTP inbox. No filesystem paths are exposed. */
public final class PhotoFtp implements Closeable {
    public interface Listener {
        boolean publish(File part, String name) throws IOException;
        void connections(int count);
        void problem(String message);
    }
    public static final int PORT=2121;
    public static final long LIMIT=64L*1024*1024;
    private byte[] password;
    private byte[] pin;
    private int loginFailures;
    private long loginPausedUntil;
    private final File dir;
    private final Listener listener;
    private final Set<Closeable> sockets = ConcurrentHashMap.newKeySet();
    private final AtomicInteger connected=new AtomicInteger();
    private final ExecutorService workers=Executors.newFixedThreadPool(3);
    private final Semaphore slots=new Semaphore(3);
    private final ServerSocket server;
    private volatile boolean stopped;

    public PhotoFtp(File dir,int port,String password,Listener listener)throws IOException {
        this(dir,port,password,listener,InetAddress.getByName("0.0.0.0"));
    }
    PhotoFtp(File dir,int port,String password,Listener listener,InetAddress bind)throws IOException {
        this.listener=listener;
        setPassword(password);
        this.dir=dir;
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("存储不可用");
        server=new ServerSocket();
        try{
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(bind,port),4);
        }catch(IOException e){server.close();throw e;}
    }
    public int port(){return server.getLocalPort();}
    static boolean validPassword(String value){
        return value!=null&&!value.trim().isEmpty()&&value.matches("[ -~]{1,64}");
    }
    public synchronized void setPassword(String value){
        if(!validPassword(value))throw new IllegalArgumentException("请输入 1 至 64 位英文、数字或半角符号，不能全为空格");
        password=value.getBytes(StandardCharsets.US_ASCII);
        loginFailures=0;
        loginPausedUntil=0;
    }
    /** The optional camera PIN supplements the main password for new sessions. */
    public synchronized void setPin(String value){
        if(value==null||(!value.isEmpty()&&!value.matches("[0-9]{6,12}")))
            throw new IllegalArgumentException("请输入 6 至 12 位数字");
        pin=value.isEmpty()?null:value.getBytes(StandardCharsets.UTF_8);
        loginFailures=0;
        loginPausedUntil=0;
    }
    private synchronized boolean paused(){
        return loginPausedUntil!=0&&System.nanoTime()-loginPausedUntil<0;
    }
    private synchronized boolean acceptsPassword(String candidate){
        if(paused())return false;
        byte[] bytes=candidate.getBytes(StandardCharsets.UTF_8);
        if(MessageDigest.isEqual(bytes,password)||(pin!=null&&MessageDigest.isEqual(bytes,pin))){
            loginFailures=0;
            return true;
        }
        if(++loginFailures>=5){
            loginPausedUntil=System.nanoTime()+TimeUnit.SECONDS.toNanos(30);
            loginFailures=0;
        }
        return false;
    }
    public void start(){new Thread(this::accept,"FrameLUT-FTP").start();}
    private static boolean local(InetAddress ip){
        return ip instanceof Inet4Address && (ip.isLoopbackAddress()||ip.isSiteLocalAddress()||ip.isLinkLocalAddress());
    }
    private void accept(){
        while(!stopped){
            try{
                Socket s=server.accept();
                if(!local(s.getInetAddress())||!local(s.getLocalAddress())||!slots.tryAcquire()){
                    s.close();continue;
                }
                sockets.add(s);
                if(stopped){drop(s);break;}
                try {
                    workers.execute(()->{
                        try{session(s);}catch(IOException ignored){}
                        finally{drop(s);slots.release();}
                    });
                }catch(RejectedExecutionException e){drop(s);break;}
            }catch(IOException e){if(!stopped)listener.problem("网络连接已中断，请重启接收");break;}
        }
    }
    private void drop(Closeable c){
        if(c!=null){sockets.remove(c);try{c.close();}catch(IOException ignored){}}
    }
    @Override public void close(){
        stopped=true;drop(server);
        for(Closeable socket:sockets)drop(socket);
        workers.shutdownNow();
    }
    private static String line(InputStream in)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        int ch;
        while((ch=in.read())!=-1&&ch!='\n'){
            if(ch!='\r')bytes.write(ch);
            if(bytes.size()>1024)throw new IOException("command too long");
        }
        return ch==-1?null:bytes.toString("UTF-8");
    }
    private static void reply(OutputStream out,String s)throws IOException{
        out.write((s+"\r\n").getBytes(StandardCharsets.UTF_8));out.flush();
    }
    private void session(Socket s)throws IOException{
        s.setSoTimeout(180000);
        s.setTcpNoDelay(true);
        InputStream in=new BufferedInputStream(s.getInputStream());
        OutputStream out=s.getOutputStream();
        boolean known=false, logged=false;
        int failures=0;
        String cwd="/";
        ServerSocket passive=null;
        try{
            reply(out,"220 FrameLUT upload service");
            while(!stopped){
                String cmd=line(in);
                if(cmd==null)break;
                int space=cmd.indexOf(' ');
                String verb=(space<0?cmd:cmd.substring(0,space)).toUpperCase(Locale.ROOT);
                String arg=space<0?"":cmd.substring(space+1);
                switch(verb){
                    case "QUIT":reply(out,"221 Bye");return;
                    case "SYST":reply(out,"215 UNIX Type: L8");continue;
                    case "FEAT":reply(out,"211-Features\r\n UTF8\r\n EPSV\r\n PASV\r\n211 End");continue;
                    case "OPTS": case "NOOP":reply(out,"200 OK");continue;
                    case "AUTH":reply(out,"502 Plain FTP only");continue;
                    case "USER":
                        if(logged){reply(out,"503 Already logged in");continue;}
                        known=arg.equals("sony");
                        reply(out,"331 Password required");continue;
                    case "PASS":
                        if(logged){reply(out,"503 Already logged in");continue;}
                        if(!known || !acceptsPassword(arg)){
                            reply(out,"530 Login incorrect");
                            listener.problem(paused()?"登录未成功，多次输错后需等 30 秒再试":"登录未成功，请检查 FTP 用户和密码");
                            if(++failures>=3)return;
                            continue;
                        }
                        logged=true;
                        listener.connections(connected.incrementAndGet());
                        reply(out,"230 Logged in");continue;
                }
                if(!logged){reply(out,"530 Login required");continue;}
                switch(verb){
                    case "TYPE": case "MODE": case "STRU": case "ALLO":case "CLNT":
                        reply(out,"200 OK"); break;
                    case "CDUP": cwd="/";reply(out,"250 OK"); break;
                    case "CWD": case "XCWD":
                        cwd=arg.equals("..")||arg.equals("/")?"/":"/"+leaf(arg);
                        reply(out,"250 Directory changed");break;
                    case "PWD": case "XPWD":reply(out,"257 \""+cwd+"\"");break;
                    case "MKD": case "XMKD":reply(out,"257 \"/"+leaf(arg)+"\" created");break;
                    case "SIZE": case "MDTM":reply(out,"550 No such file");break;
                    case "PASV":case "EPSV":
                        drop(passive);
                        passive=new ServerSocket(0,1,s.getLocalAddress());
                        sockets.add(passive);
                        passive.setSoTimeout(15000);
                        int p=passive.getLocalPort();
                        if(verb.equals("EPSV"))reply(out,"229 Entering Extended Passive Mode (|||"+p+"|)");
                        else reply(out,"227 Entering Passive Mode ("+s.getLocalAddress().getHostAddress().replace('.',',')+","+p/256+","+p%256+")");
                        break;
                    case "ABOR":drop(passive);passive=null;reply(out,"226 Aborted");break;
                    case "STOR":
                        if(passive==null){reply(out,"425 Use PASV or EPSV");break;}
                        try{
                            String name=leaf(arg);
                            if(!name.toLowerCase(Locale.ROOT).matches(".+\\.jpe?g")){
                                reply(out,"553 JPEG only");
                                listener.problem("仅接收 JPEG，请检查相机传输格式");
                                break;
                            }
                            if(dir.getUsableSpace()<LIMIT*2){reply(out,"452 Storage full");listener.problem("手机存储空间不足");break;}
                            reply(out,"150 Ready for JPEG");
                            boolean ok=receive(passive,s.getInetAddress(),name);
                            if(ok)reply(out,"226 Stored");
                            else {reply(out,"550 Invalid JPEG");listener.problem("未收到完整 JPEG，已跳过");}
                        }catch(IOException e){
                            if(!stopped){listener.problem("照片传输中断，请重传");reply(out,"426 Upload interrupted");}
                        }finally{drop(passive);passive=null;}
                        break;
                    case "LIST": case "NLST": case "MLSD":
                        if(passive==null){reply(out,"425 Use PASV");break;}
                        reply(out,"150 Listing");
                        try(Socket ignored=passive.accept()){ /* always empty */ }
                        finally{drop(passive);passive=null;}
                        reply(out,"226 OK");break;
                    default:reply(out,"502 Unsupported command");
                }
            }
        }finally{
            drop(passive);
            if(logged)listener.connections(connected.decrementAndGet());
        }
    }
    static String leaf(String input){
        String s=input.replace('\\','/');
        s=s.substring(s.lastIndexOf('/')+1).replaceAll("[^a-zA-Z0-9_.-]","_");
        if(s.length()>96)s=s.substring(s.length()-96);
        return s.equals(".")||s.equals("..")?"":s;
    }
    private boolean receive(ServerSocket passive,InetAddress peer,String name)throws IOException {
        Socket data=passive.accept();
        sockets.add(data);
        File part=null;
        try{
            if(!data.getInetAddress().equals(peer))throw new IOException("data endpoint mismatch");
            data.setSoTimeout(20000);
            part=File.createTempFile("upload-",".part",dir);
            long total=0;
            try(InputStream in=data.getInputStream();OutputStream out=new BufferedOutputStream(new FileOutputStream(part),65536)){
                byte[] block=new byte[65536];
                for(int n;(n=in.read(block))!=-1;){
                    total+=n;
                    if(total>LIMIT||stopped)throw new IOException("upload interrupted");
                    out.write(block,0,n);
                }
            }
            if(total<4)return false;
            try(RandomAccessFile file=new RandomAccessFile(part,"r")){
                if(file.readUnsignedShort()!=0xffd8)return false;
                file.seek(total-2);
                if(file.readUnsignedShort()!=0xffd9)return false;
            }
            return !stopped && listener.publish(part,name);
        }finally{
            drop(data);
            if(part!=null && part.exists())part.delete();
        }
    }
}
