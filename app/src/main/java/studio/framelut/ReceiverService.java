package studio.framelut;

import android.app.*;
import android.content.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class ReceiverService extends Service implements PhotoFtp.Listener {
    static final String STOP="studio.framelut.STOP";
    static final String CHANNEL="inbox";
    static final String PIN="camera_pin";
    static final String PASSWORD="password";
    static final AtomicInteger received=new AtomicInteger();
    static volatile boolean active;
    static volatile int clients;
    static volatile String error="";
    static volatile File last;
    interface Ui {void updated(File file);}
    static volatile Ui screen;
    private final Handler main=new Handler(Looper.getMainLooper());
    private PhotoFtp ftp;
    private final SharedPreferences.OnSharedPreferenceChangeListener credentialsChanged=(prefs,key)->{
        if(ftp==null||(!PIN.equals(key)&&!PASSWORD.equals(key)))return;
        synchronized(ftp){
            ftp.setPassword(secret(this));
            ftp.setPin(prefs.getString(PIN,""));
        }
        if(error.startsWith("登录未成功"))error="";
        signal(null);
    };
    static String randomPin(){
        return String.format(Locale.ROOT,"%06d",100000+new SecureRandom().nextInt(900000));
    }
    static String secret(Context ctx){
        SharedPreferences p=ctx.getSharedPreferences("settings",MODE_PRIVATE);
        String s=p.getString(PASSWORD,"");
        if(s.isEmpty()){
            SecureRandom rng=new SecureRandom();
            String chars="23456789abcdefghijkmnpqrstuvwxyz";
            StringBuilder key=new StringBuilder(10);
            for(int i=0;i<10;i++)key.append(chars.charAt(rng.nextInt(chars.length())));
            s=key.toString();
            p.edit().putString(PASSWORD,s).apply();
        }
        return s;
    }
    static String addresses(){
        ArrayList<String> lines=new ArrayList<>();
        try {
            for(NetworkInterface n:Collections.list(NetworkInterface.getNetworkInterfaces())){
                String name=n.getName();
                if(!n.isUp()||n.isLoopback()||name.startsWith("rmnet")||name.startsWith("tun")||name.startsWith("ccmni"))continue;
                for(InetAddress ip:Collections.list(n.getInetAddresses())){
                    if(ip instanceof Inet4Address&&ip.isSiteLocalAddress()){
                        String type=name.startsWith("wlan0")?"Wi-Fi":name.startsWith("ap")||name.startsWith("wlan1")?"热点":name;
                        lines.add(ip.getHostAddress()+"   ·   "+type);
                    }
                }
            }
        }catch(Exception ignored){}
        return lines.isEmpty()?"请打开手机热点或连接 Wi-Fi":String.join("\n",lines);
    }
    private void signal(File file){
        main.post(()->{Ui ui=screen;if(ui!=null)ui.updated(file);});
    }
    @Override public void onCreate(){
        super.onCreate();
        getSharedPreferences("settings",MODE_PRIVATE).registerOnSharedPreferenceChangeListener(credentialsChanged);
        NotificationManager manager=getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"相机连接",NotificationManager.IMPORTANCE_LOW));
    }
    private Notification notification(){
        PendingIntent open=PendingIntent.getActivity(this,1,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop=PendingIntent.getService(this,2,new Intent(this,ReceiverService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("FrameLUT 正在接收照片").setContentText("仅限可信局域网  ·  FTP 2121")
                .setContentIntent(open).setOngoing(true).addAction(new Notification.Action.Builder(null,"停止接收",stop).build()).build();
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(intent==null||STOP.equals(intent.getAction())){stopSelf();return START_NOT_STICKY;}
        if(ftp!=null)return START_NOT_STICKY;
        startForeground(21,notification());
        error="";
        try {
            File dir=PhotoStore.folder(this);
            PhotoStore.cleanParts(dir);
            ftp=new PhotoFtp(dir,PhotoFtp.PORT,secret(this),this);
            ftp.setPin(getSharedPreferences("settings",MODE_PRIVATE).getString(PIN,""));
            received.set(0);
            last=null;
            active=true;
            ftp.start();
        } catch(IOException e){error="无法监听 2121 端口，请关闭其他 FTP 应用后重试";stopSelf();}
        signal(null);
        return START_NOT_STICKY;
    }
    @Override public void onTimeout(int startId,int type){stopSelf();}
    @Override public void onDestroy(){
        active=false;
        getSharedPreferences("settings",MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(credentialsChanged);
        if(ftp!=null){ftp.close();ftp=null;}
        clients=0;
        signal(null);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public void connections(int n){
        clients=active?n:0;
        if(n>0&&error.startsWith("登录未成功"))error="";
        signal(null);
    }
    @Override public void problem(String msg){error=msg;signal(null);}
    @Override public synchronized boolean publish(File tmp,String name)throws IOException{
        if(!active)return false;
        try{
            last=PhotoStore.publish(tmp,name);
            LibraryData.received(this,last,"FTP");
            error="";received.incrementAndGet();signal(last);return true;
        }catch(IOException e){return false;}
    }
}
