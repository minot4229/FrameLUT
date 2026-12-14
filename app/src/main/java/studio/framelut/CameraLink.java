package studio.framelut;

import android.content.Context;
import android.net.*;
import android.util.Base64;

import com.jcraft.jsch.*;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One explicit, authenticated camera connection on the Wi-Fi network selected by Android. */
final class CameraLink implements Closeable, PtpWire.Factory {
    static final class Route {
        final Network network;
        final InetAddress address;
        Route(Network wifi,InetAddress gateway){network=wifi;address=gateway;}
        String host(){return address.getHostAddress();}
    }
    interface Verify {boolean match(String fingerprint);}
    static Route route(Context context){
        ConnectivityManager cm=context.getSystemService(ConnectivityManager.class);
        if(cm==null)return null;
        for(Network n:cm.getAllNetworks()){
            NetworkCapabilities cap=cm.getNetworkCapabilities(n);
            if(cap==null||!cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    ||cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN))continue;
            LinkProperties links=cm.getLinkProperties(n);
            if(links==null)continue;
            for(RouteInfo r:links.getRoutes()){
                InetAddress gw=r.getGateway();
                if(!r.isDefaultRoute()||!(gw instanceof Inet4Address)||!gw.isSiteLocalAddress())continue;
                for(LinkAddress local:links.getLinkAddresses()){
                    if(local.getAddress() instanceof Inet4Address && !local.getAddress().equals(gw)
                        &&new IpPrefix(local.getAddress(),local.getPrefixLength()).contains(gw))return new Route(n,gw);
                }
            }
        }
        return null;
    }
    private final Route route;
    private final AtomicBoolean closed=new AtomicBoolean();
    private volatile Session session;
    private volatile Socket socket;
    private final ScheduledThreadPoolExecutor timer=new ScheduledThreadPoolExecutor(1);
    private int opened;
    private volatile boolean keyPresented,verified;
    private volatile boolean timedOut;
    CameraLink(Route route){this.route=route;timer.setRemoveOnCancelPolicy(true);}
    boolean timedOut(){return timedOut;}
    private ScheduledFuture<?> deadline(long seconds)throws IOException{
        try{
            return timer.schedule(()->{timedOut=true;close();},seconds,TimeUnit.SECONDS);
        }catch(RejectedExecutionException e){throw new IOException("相机会话已结束");}
    }
    PtpWire connectPtp(byte[] guid)throws IOException{
        // Bound the second channel's initial ACK, but allow silence between camera events.
        ScheduledFuture<?> guard=deadline(30);
        try{return new PtpWire(this,guid);}finally{guard.cancel(false);}
    }
    private static final class CameraKeys implements HostKeyRepository {
        private final Verify check;
        CameraKeys(Verify check){this.check=check;}
        @Override public int check(String host,byte[] key){
            try{
                byte[] hash=MessageDigest.getInstance("SHA-256").digest(key);
                String id=Base64.encodeToString(hash,Base64.NO_WRAP|Base64.NO_PADDING);
                return check.match("SHA256:"+id)?OK:CHANGED;
            }catch(Exception e){return CHANGED;}
        }
        @Override public HostKey[] getHostKey(){return new HostKey[0];}
        @Override public HostKey[] getHostKey(String host,String type){return new HostKey[0];}
        @Override public String getKnownHostsRepositoryID(){return "FrameLUT";}
        @Override public void add(HostKey key,UserInfo user){}
        @Override public void remove(String host,String type){}
        @Override public void remove(String host,String type,byte[] key){}
    }
    void login(String user,byte[] password,Verify verify)throws IOException{
        try{
            JSch ssh=new JSch();
            final Session s=ssh.getSession(user,route.host(),22);
            session=s;
            s.setDaemonThread(true);
            s.setConfig("StrictHostKeyChecking","yes");
            s.setConfig("PreferredAuthentications","keyboard-interactive,password");
            s.setConfig("MaxAuthTries","1");
            s.setConfig("kex","ecdh-sha2-nistp256,ecdh-sha2-nistp384,ecdh-sha2-nistp521,diffie-hellman-group14-sha256");
            s.setConfig("server_host_key","ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,rsa-sha2-512,rsa-sha2-256");
            for(String dir:new String[]{"c2s","s2c"}){
                s.setConfig("cipher."+dir,"aes128-ctr,aes256-ctr");
                s.setConfig("mac."+dir,"hmac-sha2-256,hmac-sha2-512");
            }
            s.setSocketFactory(new com.jcraft.jsch.SocketFactory(){
                public Socket createSocket(String host,int port)throws IOException{
                    if(closed.get()||!route.host().equals(host)||port!=22)throw new IOException("连接已取消");
                    Socket next=new Socket();socket=next;
                    if(closed.get()){next.close();throw new IOException("连接已取消");}
                    route.network.bindSocket(next);
                    next.connect(new InetSocketAddress(route.address,port),6500);
                    next.setTcpNoDelay(true);
                    return next;
                }
                public InputStream getInputStream(Socket sock)throws IOException{return sock.getInputStream();}
                public OutputStream getOutputStream(Socket sock)throws IOException{return sock.getOutputStream();}
            });
            s.setHostKeyRepository(new CameraKeys(id->{
                keyPresented=true;
                verified=!closed.get()&&verify.match(id);
                return verified&&!closed.get();
            }));
            s.setPassword(password);
            s.setServerAliveInterval(12000);
            s.setServerAliveCountMax(2);
            if(closed.get())throw new IOException("已断开");
            s.connect(12000);
            if(!verified||!s.isConnected())throw new IOException("相机身份未确认");
        }catch(JSchException ex){
            if(keyPresented&&!verified)throw new IOException("未确认相机指纹，连接已取消");
            String msg=String.valueOf(ex.getMessage()).toLowerCase(Locale.ROOT);
            if(verified&&msg.contains("auth"))throw new IOException("相机登录失败。请核对机身访问用户名和密码，勿使用 FTP 或 Wi-Fi 密码。");
            if(msg.contains("algorithm")||msg.contains("negotiation")||msg.contains("key exchange"))
                throw new IOException("相机和手机未协商出兼容的加密方式");
            if(verified)throw new IOException("相机登录未完成。请确认机身允许当前设备连接。");
            throw new IOException("未能建立相机加密连接。请确认遥控拍摄已开，且手机加入了相机 Wi-Fi。");
        }finally{Arrays.fill(password,(byte)0);}
    }
    @Override public PtpWire.Pipe open()throws IOException{
        if(closed.get()||!verified||session==null||!session.isConnected())throw new IOException("相机会话已结束");
        boolean command=opened++==0;
        try{
            ChannelDirectTCPIP ch=(ChannelDirectTCPIP)session.openChannel("direct-tcpip");
            ch.setHost("localhost");ch.setPort(15740);
            ch.setOrgIPAddress("127.0.0.1");ch.setOrgPort(0);
            InputStream input=ch.getInputStream();
            OutputStream output=ch.getOutputStream();
            ch.connect(9000);
            return new PtpWire.Pipe(){
                final InputStream data=command?new FilterInputStream(input){
                    @Override public int read()throws IOException{
                        ScheduledFuture<?> guard=deadline(18);
                        try{return in.read();}finally{guard.cancel(false);}
                    }
                    @Override public int read(byte[] b,int off,int len)throws IOException{
                        ScheduledFuture<?> guard=deadline(18);
                        try{return in.read(b,off,len);}finally{guard.cancel(false);}
                    }
                }:input;
                public InputStream input(){return data;}
                public OutputStream output(){return output;}
                public void close(){ch.disconnect();}
            };
        }catch(JSchException ex){
            throw new IOException("已通过相机认证，但"+(command?"传图":"事件")+"通道未开启。请确认遥控拍摄设置。");
        }
    }
    @Override public void close(){
        if(!closed.compareAndSet(false,true))return;
        timer.shutdownNow();
        Socket local=socket;
        if(local!=null)try{local.close();}catch(IOException ignored){}
        Session s=session;
        if(s!=null)s.disconnect();
    }
}
