package studio.framelut;

import android.Manifest;
import android.app.PendingIntent;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.hardware.usb.*;
import android.os.Build;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static studio.framelut.Panel.*;

/** The wired session owns its input and preview. It never changes Wi-Fi routing. */
final class CableMonitor {
    static final int CAMERA_REQUEST=148;
    private static final String PERMISSION="studio.framelut.ACCEPT_USB";
    private final MainActivity a;
    private final UsbManager usb;
    private final BroadcastReceiver receiver=new BroadcastReceiver(){
        @Override public void onReceive(Context ctx,Intent intent){
            if(PERMISSION.equals(intent.getAction())){
                if(pending==null)return;
                UsbDevice d=pending;pending=null;
                if(usb.hasPermission(d)&&attached(d))launch(d);
                else a.toast("未授权 USB 设备，请在「USB」里重试");
            }else if(UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction())){
                if(pending!=null&&!attached(pending))pending=null;
                Session s=current;
                if(s!=null&&s.device!=null&&!attached(s.device))s.fail("USB 设备已拔出");
            }
        }
    };
    private boolean attached(UsbDevice d){return d.equals(usb.getDeviceList().get(d.getDeviceName()));}
    private UsbDevice pending;
    private volatile Session current;
    private Panel.Sheet sheet;
    private TextView info;
    private String last="";
    private int target;
    CableMonitor(MainActivity activity){
        a=activity;
        usb=(UsbManager)a.getSystemService(Context.USB_SERVICE);
        target=a.prefs.getInt("uvc_height",1080);
        IntentFilter filter=new IntentFilter(PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if(Build.VERSION.SDK_INT>=33)a.registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED);
        else a.registerReceiver(receiver,filter);
    }
    boolean active(){return current!=null;}
    boolean remote(){return active()&&current.remote;}
    boolean showing(){return active()&&current.visible;}
    String caption(){return active()?current.caption():"";}
    void grade(){if(active())current.grade();}
    void photoReceived(){if(active()){current.received++;refresh();}}
    void review(){if(showing())current.visible(false);}
    void resume(){
        if(active()){
            current.visible(true);
            if(!a.automatic)a.toggleFollow();
        }
    }
    void button(){if(active()&&!showing())resume();else open();}
    void latest(){
        File[] history=PhotoStore.history(a.dir);
        if(history.length>0)a.review(history[0]);
        else a.toast("还没有收到照片");
    }
    private void refresh(){
        if(a.closed)return;
        if(info!=null&&current!=null)info.setText(current.description());
        a.overlay.monitorChanged();
    }
    private TextView action(Panel.Sheet dialog,String text,boolean primary,Runnable r){
        a.gap(dialog.body,8);
        return a.add(dialog.body,a.pill(text,primary?BG:TEXT,primary?ACCENT:SOFT,r),MATCH,45,0);
    }
    private void note(Panel.Sheet dialog,String text){
        a.add(dialog.body,a.label(text,13,TEXT,true),MATCH,WRAP,0);
    }
    // Android may take a few seconds to negotiate the host role when a C-to-C
    // cable is inserted. Refresh the device area without replacing the sheet.
    private final class UsbList implements Runnable {
        final Panel.Sheet dialog;
        final LinearLayout rows;
        final boolean driver=UvcInput.installed();
        String lastKey;
        UsbList(Panel.Sheet d){
            dialog=d;rows=a.add(d.body,a.group(true),MATCH,WRAP,0);
        }
        public void run(){
            if(a.closed||sheet!=dialog||!dialog.isShowing())return;
            update();a.main.postDelayed(this,1000);
        }
        void line(String text,int color){
            TextView label=a.add(rows,a.label(text,13,color,false),MATCH,WRAP,0);
            a.pad(label,0,4);
        }
        String describe(UsbDevice d){
            String id=String.format(java.util.Locale.ROOT,"%04X:%04X",d.getVendorId(),d.getProductId());
            java.util.Set<String> classes=new java.util.LinkedHashSet<>();
            for(int i=0;i<d.getInterfaceCount()&&i<128;i++){
                UsbInterface it=d.getInterface(i);
                classes.add(it.getInterfaceClass()+"/"+it.getInterfaceSubclass());
            }
            return id+"  ·  接口 "+android.text.TextUtils.join("  ",classes);
        }
        void update(){
            java.util.Map<String,UsbDevice> devices;
            try{devices=usb==null?java.util.Collections.emptyMap():usb.getDeviceList();}
            catch(SecurityException denied){
                rows.removeAllViews();line("系统未允许列出 USB 设备",ACCENT);lastKey=null;return;
            }
            StringBuilder signature=new StringBuilder();
            for(UsbDevice d:devices.values())signature.append(d.getDeviceId()).append(describe(d));
            String key=signature.toString();
            if(key.equals(lastKey))return;
            lastKey=key;rows.removeAllViews();
            if(devices.isEmpty()){
                line("Android 报告 0 台 USB 设备  ·  等待插线",ACCENT);
                line("先拔线，在手机设置中搜索并开启 OTG。相机开机，连接 PORT 1。检测到设备后这里会自动更新。",MUTED);
                return;
            }
            for(UsbDevice d:devices.values()){
                boolean sony=UsbPtp.supports(d),video=UvcInput.supported(d);
                line("Android 已识别  ·  "+describe(d),MUTED);
                if(!sony&&!video){
                    if(d.getVendorId()==0x054c&&d.getProductId()==0x0f50)
                        line("相机当前是 MTP，请改选「遥控拍摄/传输」。",ACCENT);
                    else line("未找到兼容的 Sony Remote 或 UVC 接口。请确认相机模式。",ACCENT);
                    continue;
                }
                if(!sony&&!driver){line("此手机缺少可用的 UVC 驱动",ACCENT);continue;}
                String name=d.getProductName();
                if(name==null||name.isEmpty())name=sony?"Sony Remote":"USB Video";
                if(name.length()>28)name=name.substring(0,28);
                String title=sony?"取景并收图":"开始 USB 视频";
                a.gap(rows,6);
                a.add(rows,a.pill(title+"  ·  "+name,BG,ACCENT,()->{
                    dialog.dismiss();request(d);
                }),MATCH,45,0);
            }
        }
    }
    void open(){
        if(sheet!=null||a.closed)return;
        final Panel.Sheet d=a.new Sheet("USB 监看");
        sheet=d;
        d.dismissAction=()->{if(sheet==d){sheet=null;info=null;}};
        if(active()){
            Session s=current;
            info=a.add(d.body,a.label(s.description(),14,OK,true),MATCH,WRAP,0);
            action(d,s.visible?"回看最新照片":"返回实时监看",true,()->{
                d.dismiss();if(showing())latest();else resume();
            });
            action(d,"停止监看",false,()->{d.dismiss();stop();});
            d.note("轻点或上下轻扫隐藏工具，左右滑切换 LUT，按住比较原色。点缩略图回看照片，点「监看」返回。");
            if(s.remote)d.note("取景与收图共用一根线。拍摄和传输时取景可能短暂停顿。切到后台或拔线会结束连接。");
            if(s.device==null)d.note("这是本机生成的测试色卡，仅用于检查预览与 LUT。");
        }else{
            if(!last.isEmpty()){d.note(last);}
            UsbList list=new UsbList(d);
            list.update();
            action(d,"重新检测",false,()->{list.lastKey=null;list.update();});
            d.dismissAction=()->{
                a.main.removeCallbacks(list);
                if(sheet==d){sheet=null;info=null;}
            };
            a.main.postDelayed(list,1000);
            a.gap(d.body,16);
            note(d,"一根线拍照  ·  Sony Remote");
            d.note("相机选「遥控拍摄/传输」，保存目的地选「仅拍摄装置」，拍 JPEG 或 RAW + JPEG。手机打开 OTG，连接后点「重新检测」。无需 Wi-Fi。");
            LinearLayout prefs=a.add(d.body,a.group(false),MATCH,40,0);
            TextView slot=a.add(prefs,a.pill("卡槽 "+a.prefs.getInt("direct_slot",1),TEXT,SOFT,()->{}),0,40,1);
            slot.setOnClickListener(v->{
                int n=3-a.prefs.getInt("direct_slot",1);
                a.prefs.edit().putInt("direct_slot",n).apply();
                slot.setText("卡槽 "+n);slot.setContentDescription(slot.getText());
            });
            a.gap(prefs,8);
            TextView burst=a.add(prefs,a.pill(a.prefs.getBoolean("direct_latest",true)?"连拍只收末张":"连拍全部接收",TEXT,SOFT,()->{}),0,40,2);
            burst.setOnClickListener(v->{
                boolean value=!a.prefs.getBoolean("direct_latest",true);
                a.prefs.edit().putBoolean("direct_latest",value).apply();
                burst.setText(value?"连拍只收末张":"连拍全部接收");burst.setContentDescription(burst.getText());
            });
            a.gap(d.body,15);
            note(d,"只监看视频  ·  UVC");
            d.note("A7M5 选「USB 流式传输」后会停用照片拍摄和无线直连。下方画质只用于视频，实际按设备支持的规格选择。");
            LinearLayout sizes=a.add(d.body,a.group(false),MATCH,40,0);
            for(int h:new int[]{720,1080,1440}){
                if(sizes.getChildCount()>0)a.gap(sizes,6);
                TextView size=a.add(sizes,a.pill(h+"p",h==target?ACCENT:TEXT,SOFT,()->{}),0,40,1);
                size.setOnClickListener(v->{
                    target=h;a.prefs.edit().putInt("uvc_height",h).apply();
                    for(int i=0;i<sizes.getChildCount();i++){
                        View child=sizes.getChildAt(i);
                        if(child instanceof TextView)((TextView)child).setTextColor(v==child?ACCENT:TEXT);
                    }
                });
            }
            if(!list.driver)d.note("此手机无法加载 UVC 视频库，单线拍照仍可使用。");
            action(d,"用动态色卡测试 LUT",false,()->{d.dismiss();launch(null);});
        }
        d.show();
    }

    private void request(UsbDevice d){
        if(!attached(d)){a.toast("请先连接相机");return;}
        if(UsbPtp.supports(d)&&a.direct.active()){a.toast("请先断开 Wi-Fi 相机直连，再用 USB 取景并收图");return;}
        pending=d;
        if(UvcInput.supported(d)&&a.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){
            a.requestPermissions(new String[]{Manifest.permission.CAMERA},CAMERA_REQUEST);
            return;
        }
        permission(true);
    }
    void permission(boolean granted){
        UsbDevice d=pending;if(d==null)return;
        if(!granted){pending=null;a.toast("使用 USB 视频需要相机权限");return;}
        if(usb.hasPermission(d)){pending=null;launch(d);return;}
        Intent request=new Intent(PERMISSION).setPackage(a.getPackageName());
        PendingIntent result=PendingIntent.getBroadcast(a,d.getDeviceId(),request,
            PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        try{usb.requestPermission(d,result);}
        catch(RuntimeException error){pending=null;a.toast("无法请求 USB 权限，请重新插线");}
    }
    private void launch(UsbDevice device){
        if(active()||a.closed||a.isFinishing())return;
        if(device!=null&&UsbPtp.supports(device)&&a.direct.active()){a.toast("请先断开无线直连");return;}
        last="";
        Session s=new Session(device);current=s;
        a.viewBox.addView(s.view,2,new FrameLayout.LayoutParams(MATCH,MATCH));
        s.grade();a.refreshState();
    }
    void stop(){
        pending=null;
        Session s=current;
        if(s==null)return;
        current=null;
        s.shutdown();
        if(sheet!=null)sheet.dismiss();
        if(a.current==null&&a.immersed)a.immersive();
        a.refreshState();
    }
    void destroy(){
        stop();
        if(sheet!=null)sheet.dismiss();
        a.unregisterReceiver(receiver);
    }

    private final class Session implements MonitorView.Listener, SonyPhotos.Sink, SonyLive.Sink {
        final UsbDevice device;
        final boolean remote;
        final MonitorView view;
        final int card=a.prefs.getInt("direct_slot",1);
        final boolean lastOnly=a.prefs.getBoolean("direct_latest",true);
        final ExecutorService decode=Executors.newSingleThreadExecutor();
        final AtomicBoolean drawing=new AtomicBoolean();
        volatile boolean visible=true;
        boolean compare,slide;
        int received,fps,zeroSeconds,requested;
        volatile int width=1280,height=720;
        String state="连接中",warning="";
        volatile Surface output;
        UvcInput uvc;
        Session(UsbDevice d){
            device=d;remote=d!=null&&UsbPtp.supports(d);
            view=new MonitorView(a,this);
            view.setContentDescription("实时监看，轻点隐藏工具，长按对比原色，左右滑动切换 LUT");
            view.setOnTouchListener(gestures());
        }
        public boolean stopped(){return a.closed||current!=this;}
        String source(){return remote?"USB 取景":device==null?"测试色卡":"USB 视频";}
        String caption(){
            String progress=fps>0?height+"p · "+fps+" fps":!warning.isEmpty()?"等待画面":state;
            if(remote&&state.contains("正在接收"))progress="正在收图";
            else if(remote&&state.contains("已就绪")&&fps>0)progress+=" · 已就绪";
            if(remote&&state.startsWith("仅取景"))progress="仅取景 · "+fps+" fps";
            return source()+"  ·  "+progress+(received>0?"  ·  "+received+" 张":"");
        }
        String description(){
            return source()+"   "+state+"\n"+(fps==0?"等待画面":width+" × "+height+"   "+fps+" fps")
                +(requested>0?"   目标 "+requested+" fps":"")+"   ·   收图 "+received+" 张"
                +(warning.isEmpty()?"":"\n"+warning);
        }
        void visible(boolean live){
            visible=live;compare=false;grade();
            view.setAlpha(live?1f:0f);
            view.setImportantForAccessibility(live?View.IMPORTANT_FOR_ACCESSIBILITY_YES:View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            a.refreshState();
        }
        void grade(){view.grade(a.chosen,compare?0:a.amount);}
        void fail(String reason){
            a.post(()->{
                if(stopped())return;
                last=reason;stop();a.toast(reason);
            });
        }
        public void error(String message){fail(message);}
        public void lost(){if(!stopped())fail("预览已释放，请重新连接 USB");}
        public void fps(int frames){
            if(stopped())return;
            fps=frames;
            if(frames>0){warning="";zeroSeconds=0;}
            else if(++zeroSeconds>=8&&uvc!=null){fail("USB 视频无画面，请检查机身模式，或改选 720p 后重连");return;}
            refresh();
        }
        public void status(String message){
            a.post(()->{if(!stopped()){state=message;refresh();}});
        }
        public void noFrame(String message){
            a.post(()->{if(!stopped()){warning=message;refresh();a.toast(message);}});
        }
        public void ready(Surface surface){
            if(stopped())return;
            output=surface;
            if(remote){
                new Thread(this::watch,"FrameLUT-USB-Remote").start();
            }else if(device==null){
                state="本机生成";decode.execute(this::chart);
            }else{
                uvc=new UvcInput(a,device,surface,target,new UvcInput.Events(){
                    public void mode(int w,int h,int rate){
                        a.post(()->{if(!stopped()){requested=rate;format(w,h);state="UVC";refresh();}});
                    }
                    public void failed(String reason){fail(reason);}
                });
            }
        }
        private void watch(){
            try(UsbPtp wire=new UsbPtp(usb,device)){
                if(!stopped())new SonyPhotos(wire,this,new SonyLive(wire,this)).watch(card,lastOnly);
            }catch(IOException e){fail(e.getMessage()==null?"USB 连接中断":e.getMessage());}
            catch(InterruptedException e){Thread.currentThread().interrupt();fail("USB 连接已结束");}
            catch(RuntimeException|OutOfMemoryError e){fail("无法读取 USB 相机，请检查遥控拍摄设置");}
        }
        public void received(String name,byte[] jpeg)throws IOException{
            if(stopped())return;
            SonyPhotos.verifyJpeg(jpeg);
            if(a.dir.getUsableSpace()<PhotoFtp.LIMIT*2L)throw new IOException("手机存储空间不足");
            File part=File.createTempFile("wired-",".part",a.dir);
            try{
                try(OutputStream out=new FileOutputStream(part)){out.write(jpeg);}
                if(stopped())return;
                File file=PhotoStore.publish(part,name);
                a.post(()->{if(!stopped())a.onDirectPhoto(file);});
            }finally{if(part.exists())part.delete();}
        }
        public boolean accepting(){return visible&&!drawing.get()&&!stopped();}
        public void frame(byte[] data,int offset,int length){
            if(!accepting()||!drawing.compareAndSet(false,true))return;
            try{decode.execute(()->{
                Bitmap frame=null;
                try{
                    if(stopped())return;
                    BitmapFactory.Options opts=new BitmapFactory.Options();opts.inJustDecodeBounds=true;
                    BitmapFactory.decodeByteArray(data,offset,length,opts);
                    if(opts.outWidth<=0||opts.outHeight<=0||opts.outWidth>4096||opts.outHeight>4096
                            ||(long)opts.outWidth*opts.outHeight>9000000)return;
                    opts.inJustDecodeBounds=false;
                    frame=BitmapFactory.decodeByteArray(data,offset,length,opts);
                    if(frame==null||stopped())return;
                    int w=frame.getWidth(),h=frame.getHeight();
                    if(w!=width||h!=height)a.post(()->{if(!stopped())format(w,h);});
                    Canvas canvas=output.lockCanvas(null);
                    try{
                        canvas.drawBitmap(frame,null,new Rect(0,0,canvas.getWidth(),canvas.getHeight()),null);
                    }finally{output.unlockCanvasAndPost(canvas);}
                }catch(RuntimeException|OutOfMemoryError e){fail("USB 取景解码失败");}
                finally{if(frame!=null)frame.recycle();drawing.set(false);}
            });}catch(RejectedExecutionException e){drawing.set(false);}
        }
        void format(int w,int h){width=w;height=h;view.format(w,h);}
        void chart(){
            Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
            int[] bars={0xffeeeeee,0xffeed241,0xff30d8df,0xff43bc6a,0xffdb4ba8,0xffea443a,0xff3464eb,0xff171719};
            long start=SystemClock.uptimeMillis();
            try{
                while(!stopped()){
                    long time=SystemClock.uptimeMillis();
                    Canvas c=output.lockCanvas(null);
                    try{
                        int w=c.getWidth(),h=c.getHeight();
                        for(int i=0;i<bars.length;i++){
                            paint.setColor(bars[i]);c.drawRect(i*w/8,0,(i+1)*w/8,h*.68f,paint);
                        }
                        for(int i=0;i<16;i++){
                            paint.setColor(Color.rgb(i*17,i*17,i*17));c.drawRect(i*w/16,h*.68f,(i+1)*w/16,h*.82f,paint);
                        }
                        paint.setColor(0xff16171a);c.drawRect(0,h*.82f,w,h,paint);
                        paint.setColor(Color.WHITE);paint.setTextSize(h*.042f);
                        c.drawText("FrameLUT    /    LUT TEST    ·    720p",w*.045f,h*.92f,paint);
                        c.drawCircle(w*(.55f+.40f*((time-start)%3000/3000f)),h*.90f,h*.022f,paint);
                    }finally{output.unlockCanvasAndPost(c);}
                    Thread.sleep(Math.max(1,33+time-SystemClock.uptimeMillis()));
                }
            }catch(InterruptedException e){Thread.currentThread().interrupt();}
            catch(RuntimeException e){fail("无法显示测试色卡");}
        }
        View.OnTouchListener gestures(){
            GestureDetector detector=new GestureDetector(a,new GestureDetector.SimpleOnGestureListener(){
                @Override public boolean onDown(MotionEvent e){return true;}
                @Override public boolean onSingleTapUp(MotionEvent e){if(showing())a.immersive();return true;}
                @Override public void onLongPress(MotionEvent e){
                    if(!showing()||slide)return;
                    compare=true;grade();view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                }
                @Override public boolean onScroll(MotionEvent e,MotionEvent to,float dx,float dy){
                    if(e==null||compare)return false;
                    float dist=Math.abs(to.getY()-e.getY());
                    if(slide||dist>Math.abs(to.getX()-e.getX())*1.2f)slide=a.slideControls(dist,false);
                    return slide;
                }
                @Override public boolean onFling(MotionEvent e,MotionEvent to,float vx,float vy){
                    if(e==null||slide||compare||Math.abs(vx)<=Math.abs(vy)||Math.abs(to.getX()-e.getX())<view.getWidth()*.1)return false;
                    a.moveLook(vx>0?-1:1);return true;
                }
            });
            return new View.OnTouchListener(){
                float y;
                public boolean onTouch(View v,MotionEvent event){
                    if(!visible)return false;
                    int act=event.getActionMasked();
                    if(act==MotionEvent.ACTION_DOWN)y=event.getY();
                    detector.onTouchEvent(event);
                    if(act==MotionEvent.ACTION_UP||act==MotionEvent.ACTION_CANCEL){
                        if(slide){a.slideControls(act==MotionEvent.ACTION_UP?Math.abs(event.getY()-y):0,true);slide=false;}
                        if(compare){compare=false;grade();}
                    }
                    return true;
                }
            };
        }
        void shutdown(){
            if(uvc!=null)uvc.close();
            decode.shutdownNow();
            view.release();
            a.viewBox.removeView(view);
        }
    }
}
