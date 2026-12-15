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
import studio.framelut.UsbDiscovery.Target;
import static studio.framelut.Panel.*;

/** The wired session owns its input and preview. It never changes Wi-Fi routing. */
final class CableMonitor {
    static final int CAMERA_REQUEST=148;
    private static final String PERMISSION="studio.framelut.ACCEPT_USB";
    // Log stages only while the USB panel/session is in use. Never include
    // serial numbers, product names, filenames or image contents.
    private void trace(String stage){
        android.util.Log.i("FrameLUT.USB",stage);
        String time=new java.text.SimpleDateFormat("HH:mm:ss",java.util.Locale.ROOT).format(new java.util.Date());
        String log=history()+time+" "+stage+"\n";
        if(log.length()>3000)log=log.substring(log.indexOf('\n',log.length()-3000)+1);
        a.prefs.edit().putString("usb_log",log).apply();
    }
    String history(){return a.prefs.getString("usb_log","");}
    private void showHistory(){
        Panel.Sheet d=a.new Sheet("USB 连接记录");
        TextView lines=a.add(d.body,a.label(history(),12,TEXT,false),MATCH,WRAP,0);
        lines.setTextIsSelectable(true);
        action(d,"清空连接记录",false,()->{a.prefs.edit().remove("usb_log").apply();d.dismiss();});
        d.show();
    }
    private final MainActivity a;
    private final UsbManager usb;
    private final BroadcastReceiver receiver=new BroadcastReceiver(){
        @Override public void onReceive(Context ctx,Intent intent){
            if(PERMISSION.equals(intent.getAction())){
                if(pending==null)return;
                UsbDevice d=pending;pending=null;
                if(!attached(d))rejected("授权时 USB 设备已断开，请重新插线");
                else if(usb.hasPermission(d))launch(d);
                else rejected("未授权 USB 设备，请在「USB」里重试");
            }else if(UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction())){
                if(pending!=null&&!attached(pending))rejected("授权时 USB 设备已断开，请重新插线");
                Session s=current;
                if(s!=null&&s.device!=null&&!attached(s.device))s.fail("USB 设备已拔出");
            }
        }
    };
    private boolean attached(UsbDevice d){
        try{
            UsbDevice actual=usb.getDeviceList().get(d.getDeviceName());
            return actual!=null&&actual.getVendorId()==d.getVendorId()&&actual.getProductId()==d.getProductId();
        }catch(SecurityException denied){return false;}
    }
    // Android grants access to the USB handler selected by the user. Never
    // treat the intent itself as a grant or trust its interface descriptors.
    void usbIntent(Intent intent){
        if(usb==null||intent==null||!UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction()))return;
        try{
            android.os.Parcelable extra=intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if(!(extra instanceof UsbDevice))return;
            UsbDevice d=usb.getDeviceList().get(((UsbDevice)extra).getDeviceName());
            if(!UsbPtp.a7m5(d)||!usb.hasPermission(d)||active()||pending!=null||a.closed)return;
            if(waitForVideo)return;
            trace("Android 已授权 A7M5 遥控接口，直接连接");
            if(sheet!=null)sheet.dismiss();
            request(d);
        }catch(SecurityException|android.os.BadParcelableException ignored){
            // Manual discovery still checks UsbManager and can request access.
        }
    }
    private void rejected(String message){
        pending=null;last=message;trace(message);a.toast(message);
    }
    private UsbDevice pending;
    private boolean waitForVideo;
    private volatile Session current;
    private Panel.Sheet sheet;
    private Panel.Sheet propertySheet;
    private Panel.Sheet toolsSheet;
    private GuideChoices guideChoices;
    private TextView info;
    private String last="";
    private int target;
    CableMonitor(MainActivity activity){
        a=activity;
        usb=(UsbManager)a.getSystemService(Context.USB_SERVICE);
        target=a.prefs.getInt("uvc_height",720);
        IntentFilter filter=new IntentFilter(PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if(Build.VERSION.SDK_INT>=33)a.registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED);
        else a.registerReceiver(receiver,filter);
    }
    boolean active(){return current!=null;}
    boolean remote(){return active()&&current.remote;}
    boolean showing(){return active()&&current.visible;}
    String caption(){return active()?current.caption():"";}
    String cameraBar(){
        return remote()&&showing()&&a.prefs.getBoolean("camera_bar",true)?current.bar:"";
    }
    String cameraSide(){
        if(!remote()||!showing()||current.camera==null||!a.prefs.getBoolean("camera_side",true))return "";
        String lut="LUT  原图";
        if(a.chosen!=Look.ORIGINAL&&!current.compare&&a.amount>0){
            String name=a.chosen.name.replace('\n',' ').trim();
            if(name.codePointCount(0,name.length())>8)name=name.substring(0,name.offsetByCodePoints(0,7))+"…";
            lut="LUT  "+a.amount+"%\n"+name;
        }
        return current.side.isEmpty()?lut:current.side+"\n"+lut;
    }
    void grade(){if(active())current.grade();}
    boolean aidEnabled(String key){return a.prefs.getBoolean("monitor_"+key,false);}
    void toggleAid(String key){
        a.prefs.edit().putBoolean("monitor_"+key,!aidEnabled(key)).apply();
        grade();
    }
    private int aidMask(){
        return (aidEnabled("zebra")?MonitorView.ZEBRA:0)
            |(aidEnabled("peaking")?MonitorView.PEAKING:0)
            |(aidEnabled("false_color")?MonitorView.FALSE_COLOR:0)
            |(aidEnabled("histogram")?MonitorView.HISTOGRAM:0)
            |(aidEnabled("post_lut")?MonitorView.POST_LUT:0);
    }
    private static final float[] ASPECTS={0,1,4f/5,16f/9,2.39f,9f/16};
    private int choice(String key,int fallback,int length){
        int index=a.prefs.getInt("monitor_"+key,fallback);
        return index<0||index>=length?fallback:index;
    }
    private static final int[] LEVELS={70,85,90,95,100};
    private LinearLayout toolsRow(Panel.Sheet d){
        a.gap(d.body,7);
        return a.add(d.body,a.group(false),MATCH,44,0);
    }
    private void aidButton(LinearLayout row,String key,String on,String off){
        if(row.getChildCount()>0)a.gap(row,7);
        TextView button=a.add(row,a.pill("",TEXT,SOFT,()->{}),0,MATCH,1);
        Runnable render=()->{
            boolean enabled=aidEnabled(key);
            button.setText(enabled?on:off);
            button.setTextColor(enabled?ACCENT:TEXT);
            button.setSelected(enabled);
            button.setContentDescription(button.getText());
        };
        button.setOnClickListener(v->{toggleAid(key);render.run();});
        render.run();
    }
    private void options(Panel.Sheet d,String title,String key,int fallback,String... labels){
        a.gap(d.body,12);note(d,title);
        TextView[] buttons=new TextView[labels.length];
        Runnable render=()->{
            int selected=choice(key,fallback,labels.length);
            for(int i=0;i<buttons.length;i++){
                buttons[i].setSelected(i==selected);
                buttons[i].setTextColor(i==selected?BG:TEXT);
                buttons[i].setBackground(a.box(i==selected?ACCENT:SOFT,22,0));
            }
        };
        LinearLayout row=null;
        int columns=labels.length>5?3:labels.length;
        for(int i=0;i<labels.length;i++){
            final int index=i;
            if(i%columns==0)row=toolsRow(d);else a.gap(row,5);
            buttons[i]=a.add(row,a.pill(labels[i],TEXT,SOFT,()->{
                a.prefs.edit().putInt("monitor_"+key,index).apply();
                render.run();grade();
            }),0,MATCH,1);
            a.pad(buttons[i],2,0);
            buttons[i].setContentDescription(title+" "+labels[i]);
        }
        render.run();
    }
    void openTools(){
        if(toolsSheet!=null||a.closed)return;
        Panel.Sheet d=a.new Sheet("监看辅助");toolsSheet=d;
        d.dismissAction=()->{if(toolsSheet==d)toolsSheet=null;};
        if(!active())action(d,"试用动态色卡",true,()->{
            d.dismiss();launch(null);
            if(active()&&current.device==null)a.toast("点「辅助 → 模拟拍照」可生成测试照片并回看");
        });
        else{
            Session session=current;
            if(!showing())action(d,"返回实时监看",true,()->{d.dismiss();resume();});
            else if(session.device==null)action(d,"模拟拍照并回看",true,()->{
                d.dismiss();session.captureChart=true;
            });
            if(session.device==null)action(d,"停止测试色卡",false,()->{d.dismiss();if(current==session)stop();});
        }
        d.note("仅叠加在实时画面上。长按查看原色时会隐藏本页效果。");
        LinearLayout exposure=toolsRow(d);
        aidButton(exposure,"histogram","直方图 · 开","直方图 · 关");
        aidButton(exposure,"zebra","斑马纹 · 开","斑马纹 · 关");
        LinearLayout focus=toolsRow(d);
        aidButton(focus,"peaking","对焦峰值 · 开","对焦峰值 · 关");
        aidButton(focus,"false_color","伪色 · 开","伪色 · 关");
        aidButton(toolsRow(d),"post_lut","曝光分析  ·  LUT 后","曝光分析  ·  LUT 前");
        options(d,"斑马纹亮度阈值","threshold",3,"70%","85%","90%","95%","100%");
        options(d,"峰值颜色","peak_color",0,"红色","黄色","青色");
        options(d,"峰值灵敏度","sensitivity",1,"低","中","高");
        options(d,"画幅参考线","aspect",0,"关闭","1:1","4:5","16:9","2.39:1","9:16");
        d.note("亮度按 SDR 预览信号估算。直方图、斑马纹和伪色共用分析位置。峰值根据输入画面的边缘反差显示。");
        d.note("伪色按亮度分段。紫色低于 5%，蓝色 5–15%，绿色 40–50%，粉色 60–70%，黄色 90–95%，红色达到 95%。");
        d.show();
    }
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
        final boolean available=usb!=null&&a.getPackageManager().hasSystemFeature(PackageManager.FEATURE_USB_HOST);
        final UsbDiscovery discovery=new UsbDiscovery();
        final TextView remoteButton,waitButton;
        String lastKey,lastTrace;
        int grantDevice=-1;
        long grantDeadline;
        boolean sawHid,sawVideo;
        UsbList(Panel.Sheet d){
            dialog=d;
            remoteButton=action(d,"遥控拍摄/控制",true,()->toggleWaiting(Target.REMOTE));
            d.note("拍照片  ·  机身按快门，手机实时看 LUT 并收 JPEG。A7M5 取景约 1024 × 680，最高 30 fps。");
            waitButton=action(d,"等待并启动索尼 USB 视频",false,()->toggleWaiting(Target.VIDEO));
            rows=a.add(d.body,a.group(true),MATCH,WRAP,0);
            if(usb==null){remoteButton.setEnabled(false);waitButton.setVisibility(View.GONE);}
        }
        boolean waiting(){return discovery.target()!=Target.NONE;}
        boolean wantPhoto(){return discovery.target()==Target.REMOTE;}
        void waiting(Target value){
            waitForVideo=value==Target.VIDEO;
            if(value==Target.NONE)discovery.cancel();else discovery.arm(SystemClock.elapsedRealtime(),value);
            lastKey=null;
            String photo=wantPhoto()?"等待遥控拍摄连接 · 点此取消":"遥控拍摄/控制";
            remoteButton.setText(photo);remoteButton.setContentDescription(photo);
            String title=value==Target.VIDEO?"等待索尼视频中 · 点此取消":"等待并启动索尼 USB 视频";
            waitButton.setText(title);waitButton.setContentDescription(title);
            if(waiting())dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        void toggleWaiting(Target value){
            waiting(discovery.target()==value?Target.NONE:value);
            trace(waiting()?(wantPhoto()?"等待遥控拍摄":"等待索尼视频")+"，限本次面板 2 分钟":"取消等待");
            a.main.removeCallbacks(this);run();
        }
        public void run(){
            if(a.closed||sheet!=dialog||!dialog.isShowing())return;
            if(waiting()&&!discovery.armed(SystemClock.elapsedRealtime())){
                String expected=wantPhoto()?"遥控拍摄/传输":"USB 流式传输";
                waiting(Target.NONE);trace("等待超时 · "+expected);a.toast("请确认机身已选择「"+expected+"」");
            }
            if(dialog.getWindow().getDecorView().hasWindowFocus())update();
            if(dialog.isShowing())a.main.postDelayed(this,waiting()?180:750);
        }
        void line(String text,int color){
            TextView label=a.add(rows,a.label(text,13,color,false),MATCH,WRAP,0);
            label.setLineSpacing(a.dp(3),1);a.pad(label,0,4);
        }
        UsbDiscovery.State state(int count){
            // This sticky broadcast is not part of the public SDK on all ROMs.
            // Never require it for access or equate missing extras with "OTG off".
            Boolean host=null,connected=null;
            if(available&&count==0){
                try{
                    Intent i=a.registerReceiver(null,new IntentFilter("android.hardware.usb.action.USB_STATE"));
                    if(i!=null&&i.hasExtra("host_connected"))host=i.getBooleanExtra("host_connected",false);
                    if(i!=null&&i.hasExtra("connected"))connected=i.getBooleanExtra("connected",false);
                }catch(RuntimeException ignored){/* Role hints unavailable on this device. */}
            }
            return discovery.sample(SystemClock.elapsedRealtime(),available,host,connected,count);
        }
        void explain(UsbDiscovery.State state){
            if(wantPhoto()&&state!=UsbDiscovery.State.UNAVAILABLE){
                line(state==UsbDiscovery.State.PERIPHERAL?"请拔掉电脑线，开启 OTG":"请用数据线连接相机 PORT 1",ACCENT);
                line("相机切到照片模式，在「设置 → USB → USB 连接模式(PORT1)」选「遥控拍摄/传输」。连接后会自动请求授权。",MUTED);
                return;
            }
            switch(state){
                case UNAVAILABLE:
                    line("系统未声明支持 USB 主机模式",ACCENT);
                    line("若接入相机后仍无设备，可用 Wi-Fi 直连收图。",MUTED);
                    return;
                case PERIPHERAL:
                    line("手机当前是 USB 从设备",ACCENT);
                    line("请拔掉电脑线，在手机设置开启 OTG，再将手机直连相机。若已接相机，检查 USB 控制方是否可选「本机」。",MUTED);
                    return;
                case HOST_WAITING:
                    line("手机已进入主机模式，等待相机",OK);
                    line("若机身弹出 USB 菜单，请选择「USB 流式传输」或「遥控拍摄/传输」。",MUTED);
                    return;
                case HOST_EMPTY:
                    if(sawVideo||sawHid){
                        line(sawVideo?"索尼视频接口已断开":"索尼设备切换模式后未重新出现",ACCENT);
                        line("拔线，将「USB 连接模式 (PORT2)」直接设为「USB 流式传输」，点等待启动，再接 PORT 2 测试。拍照时请选「遥控拍摄/传输」。",MUTED);
                        return;
                    }
                    line("主机模式已就绪，未识别到相机",ACCENT);
                    line("检查机身 USB 模式。若无提示，用相机电池供电，暂关「USB 电源供给」，换数据线或接 PORT 2 测试 720p。",MUTED);
                    return;
                case IDLE:
                    line("未检测到 USB 主机连接",ACCENT);
                    break;
                default:
                    line("Android 报告 0 台 USB 设备，角色未知",ACCENT);
            }
            line("拔线后开启手机 OTG。相机开机，将 PORT 1 设为「连接时选择」，用数据线直连。若无反应，可在手机端换用 OTG 转接头。",MUTED);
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
            UsbDiscovery.State state=state(devices.size());
            StringBuilder signature=new StringBuilder(state.name());
            for(UsbDevice d:devices.values())signature.append(d.getDeviceId()).append(describe(d));
            String key=signature.toString();
            if(!key.equals(lastTrace)){
                lastTrace=key;
                trace("检测 "+state+" · "+devices.size()+" 台设备");
                for(UsbDevice d:devices.values()){
                    if(d.getVendorId()==0x054c||UvcInput.supported(d))trace("设备 "+describe(d));
                }
            }
            if(waiting()&&devices.size()==1&&sheet==dialog&&pending==null&&!active()){
                UsbDevice d=devices.values().iterator().next();
                if(discovery.matches(SystemClock.elapsedRealtime(),dialog.isShowing()&&
                        dialog.getWindow().getDecorView().hasWindowFocus(),d.getVendorId(),UsbPtp.supports(d),UvcInput.supported(d))){
                    // Give the system's attach handler time to supply its grant
                    // before starting a separate manual permission request.
                    if(wantPhoto()&&UsbPtp.a7m5(d)&&!usb.hasPermission(d)){
                        if(grantDevice!=d.getDeviceId()){
                            grantDevice=d.getDeviceId();grantDeadline=SystemClock.elapsedRealtime()+1400;
                        }
                        if(SystemClock.elapsedRealtime()<grantDeadline)return;
                    }
                    trace(wantPhoto()?"匹配遥控拍摄，开始连接":"匹配索尼视频，开始连接");
                    waiting(Target.NONE);dialog.dismiss();request(d);return;
                }
            }
            if(key.equals(lastKey))return;
            lastKey=key;rows.removeAllViews();
            if(usb!=null)waitButton.setVisibility(View.VISIBLE);
            if(devices.isEmpty()){
                explain(state);
                return;
            }
            for(UsbDevice d:devices.values()){
                boolean sony=UsbPtp.supports(d),video=UvcInput.supported(d);
                if(video&&d.getVendorId()==0x054c)sawVideo=true;
                line("Android 已识别  ·  "+describe(d),MUTED);
                if(!sony&&!video){
                    if(d.getVendorId()==0x054c&&d.getProductId()==0x096f&&d.getInterfaceCount()>0&&
                            d.getInterface(0).getInterfaceClass()==UsbConstants.USB_CLASS_HID){
                        sawHid=true;
                        line(wantPhoto()?"请在相机上选择「遥控拍摄/传输」。":"索尼设备已接入，等待机身切换模式。请在相机上选「USB 流式传输」或「遥控拍摄/传输」。",ACCENT);
                    }else if(d.getVendorId()==0x054c&&d.getProductId()==0x0f50)
                        line("相机当前是 MTP，请改选「遥控拍摄/传输」。",ACCENT);
                    else line("未找到兼容的 Sony Remote 或 UVC 接口。请确认相机模式。",ACCENT);
                    continue;
                }
                if(!sony&&!driver&&SonyUvc.find(d)==null){line("此手机缺少可用的 UVC 驱动",ACCENT);continue;}
                if(!waiting())waitButton.setVisibility(View.GONE);
                if(sony&&devices.size()==1){
                    line("已检测到遥控拍摄接口，点上方「遥控拍摄/控制」取景并收图。",OK);
                    continue;
                }
                if(wantPhoto()&&video){
                    line("相机当前在 USB 流式传输。请拔线，将机身 USB 连接模式改为「遥控拍摄/传输」后重新连接。",ACCENT);
                    continue;
                }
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
    private int guideMask(){
        int manual=a.prefs.getInt("composition_lines",0);
        return remote()&&current.camera!=null?current.camera.guides(manual,a.prefs.getBoolean("follow_grid",true)):manual;
    }
    private final class GuideChoices {
        final TextView thirds,diagonal,follow,summary;
        GuideChoices(Panel.Sheet d){
            a.gap(d.body,10);
            note(d,"构图辅助");
            a.gap(d.body,7);
            LinearLayout row=a.add(d.body,a.group(false),MATCH,40,0);
            thirds=a.add(row,a.pill("",TEXT,SOFT,()->change(SonyInfo.THIRDS)),0,40,1);
            a.gap(row,6);
            diagonal=a.add(row,a.pill("",TEXT,SOFT,()->change(SonyInfo.DIAGONALS)),0,40,1);
            if(!active()||remote()){
                a.gap(row,6);
                follow=a.add(row,a.pill("",TEXT,SOFT,()->change(0)),0,40,1.2f);
                summary=a.add(d.body,a.label("",12,MUTED,false),MATCH,WRAP,0);
                a.pad(summary,0,5);
            }else{follow=null;summary=null;}
            update();
        }
        void change(int bit){
            SharedPreferences.Editor prefs=a.prefs.edit();
            if(bit==0)prefs.putBoolean("follow_grid",!a.prefs.getBoolean("follow_grid",true));
            else{
                prefs.putInt("composition_lines",(guideMask()&(SonyInfo.THIRDS|SonyInfo.DIAGONALS))^bit);
                if(follow!=null)prefs.putBoolean("follow_grid",false);
            }
            prefs.apply();update();
            if(active())current.view.guides(guideMask());
        }
        void mark(TextView item,String text,boolean on){
            item.setText(text+(on?" · 开":" · 关"));item.setTextColor(on?ACCENT:TEXT);
            item.setContentDescription(item.getText());item.setSelected(on);
        }
        void update(){
            int mask=guideMask();
            mark(thirds,"三分线",(mask&SonyInfo.THIRDS)!=0);
            mark(diagonal,"米字线",(mask&SonyInfo.DIAGONALS)!=0);
            if(follow!=null){
                boolean enabled=a.prefs.getBoolean("follow_grid",true);
                mark(follow,"跟随机身",enabled);
                summary.setText(!enabled?"手机手动构图，两种线可叠加。":
                    remote()&&current.camera!=null?current.camera.gridNote():"遥控连接后读取机身网格开关。点线型可改用手机设置。");
            }
        }
    }
    void showCameraInfo(){
        if(!remote()||propertySheet!=null)return;
        Session session=current;
        Panel.Sheet d=a.new Sheet("机身信息");propertySheet=d;
        TextView head=a.add(d.body,a.label("",13,OK,true),MATCH,WRAP,0);
        boolean[] raw={false};
        TextView choose=action(d,"查看其他设备参数",false,()->{});
        TextView list=a.add(d.body,a.label("",13,TEXT,false),MATCH,WRAP,0);
        list.setLineSpacing(a.dp(6),1);list.setTextIsSelectable(true);
        Runnable render=()->{
            SonyInfo data=session.camera;
            if(data==null){head.setText("等待机身参数 · 需要 Sony Remote 连接");return;}
            head.setText("已读取 "+data.size()+" 项  ·  "+session.width+" × "+session.height+"  ·  "+session.fps+" fps\n"+data.gridNote());
            choose.setText(raw[0]?"返回拍摄参数":"查看其他设备参数");choose.setContentDescription(choose.getText());
            String details=data.details(raw[0]);
            if(!details.contentEquals(list.getText()))list.setText(details);
        };
        choose.setOnClickListener(v->{raw[0]=!raw[0];render.run();});
        d.note("数值跟随机身刷新。未识别的参数以属性代码和原始数值显示，文本和私密标识已隐藏。");
        d.dismissAction=()->{if(propertySheet==d)propertySheet=null;session.updateInfo=null;};
        session.updateInfo=render;render.run();d.show();
    }
    private void remoteOptions(Panel.Sheet d){
        a.gap(d.body,8);
        LinearLayout row=a.add(d.body,a.group(false),MATCH,40,0);
        remoteOption(row,"机身对焦框","remote_af");
        a.gap(row,8);
        remoteOption(row,"细节增强","remote_detail");
        a.gap(d.body,8);
        LinearLayout values=a.add(d.body,a.group(false),MATCH,40,0);
        remoteOption(values,"左侧参数","camera_bar");
        a.gap(values,8);
        remoteOption(values,"右侧状态","camera_side");
        if(remote())action(d,"全部机身信息",false,this::showCameraInfo);
        d.note("左侧曝光、右侧状态跟随机身更新。收起工具后两栏仍保留。点任一栏单独隐藏，长按看详情。唤回工具后点「参数」或「状态」恢复。");
        d.note("白框表示机身给出的区域，绿色表示合焦，蓝色表示追踪。细节增强只用于放大的取景画面。");
    }
    private void remoteOption(LinearLayout row,String title,String key){
        boolean enabled=a.prefs.getBoolean(key,true);
        TextView item=a.add(row,a.pill(title+(enabled?" · 开":" · 关"),enabled?ACCENT:TEXT,SOFT,()->{}),0,40,1);
        item.setOnClickListener(v->{
            boolean next=!a.prefs.getBoolean(key,true);
            a.prefs.edit().putBoolean(key,next).apply();
            item.setText(title+(next?" · 开":" · 关"));item.setContentDescription(item.getText());
            item.setTextColor(next?ACCENT:TEXT);
            if(remote()){current.grade();refresh();}
        });
    }
    void open(){
        if(sheet!=null||a.closed)return;
        final Panel.Sheet d=a.new Sheet(remote()?"遥控拍摄/控制":"USB 监看");
        sheet=d;
        d.dismissAction=()->{if(sheet==d){sheet=null;info=null;guideChoices=null;}};
        if(active()){
            Session s=current;
            info=a.add(d.body,a.label(s.description(),14,OK,true),MATCH,WRAP,0);
            action(d,s.visible?"回看最新照片":"返回实时监看",true,()->{
                d.dismiss();if(showing())latest();else resume();
            });
            action(d,"停止监看",false,()->{d.dismiss();stop();});
            guideChoices=new GuideChoices(d);
            if(s.remote)remoteOptions(d);
            d.note("轻点或上下轻扫隐藏工具，左右滑切换 LUT，按住比较原色。点缩略图回看照片，点「监看」返回。");
            if(s.remote)d.note("等「已就绪」后按机身快门。点收图提示或缩略图回看，点「监看」返回。照片保存在 FrameLUT 预览缓存里。拍摄和传输时取景可能短暂停顿。");
            if(s.device==null)d.note("这是本机生成的测试色卡，仅用于检查预览与 LUT。");
        }else{
            if(!last.isEmpty()){d.note(last);}
            UsbList list=new UsbList(d);
            list.update();
            action(d,"重新检测",false,()->{list.lastKey=null;list.update();});
            d.dismissAction=()->{
                a.main.removeCallbacks(list);
                list.discovery.cancel();
                if(sheet==d){sheet=null;info=null;guideChoices=null;waitForVideo=false;}
            };
            a.main.postDelayed(list,1000);
            guideChoices=new GuideChoices(d);
            a.gap(d.body,16);
            note(d,"一根线拍照  ·  Sony Remote");
            d.note("机身选「遥控拍摄/传输」，保存目的地选「目的地＋拍摄装置」。拍 JPEG 或 RAW + JPEG 仅传 JPEG。手机逐张接收，相机保留原片。点上方「遥控拍摄/控制」，可先点再插线。");
            d.note("首次接入 A7M5 时，如果系统提供「始终使用 FrameLUT 打开」，勾选后可减少重复授权。");
            d.note("选「仅拍摄装置」时从卡上读取新 JPEG，下面的卡槽和连拍选项仅用于读卡。");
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
            remoteOptions(d);
            a.gap(d.body,15);
            note(d,"只监看视频  ·  UVC");
            d.note("要 1080p 60 fps，请接 A7M5 的 PORT 1，在机身「USB 流式传输 → 输出分辨率/帧速率」选 HD 1080p 60p。此模式只拍视频，不能拍照片。");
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
            TextView quality=action(d,qualityLabel(),false,()->{});
            quality.setOnClickListener(v->{
                a.prefs.edit().putBoolean("uvc_full4k",!a.prefs.getBoolean("uvc_full4k",false)).apply();
                quality.setText(qualityLabel());quality.setContentDescription(quality.getText());
            });
            d.note("点按切换 A7M5 的 4K 预览清晰度。仅影响手机显示，机身输出不变。");
            if(!list.driver)d.note("此手机无法加载 UVC 视频库，单线拍照仍可使用。");
            action(d,"用动态色卡测试 LUT",false,()->{d.dismiss();launch(null);});
        }
        action(d,"监看辅助",false,()->{d.dismiss();openTools();});
        action(d,"查看 USB 连接记录",false,this::showHistory);
        d.show();
    }

    private String qualityLabel(){
        return a.prefs.getBoolean("uvc_full4k",false)?"4K 输入  ·  原始 4K 预览":"4K 输入  ·  流畅 1080p 预览";
    }
    private void request(UsbDevice d){
        if(!attached(d)){rejected("USB 设备已断开，请重新连接相机");return;}
        if(UsbPtp.supports(d)&&a.direct.active()){a.toast("请先断开 Wi-Fi 相机直连，再用 USB 取景并收图");return;}
        pending=d;
        if(UvcInput.supported(d)&&a.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){
            trace("申请相机权限");
            a.requestPermissions(new String[]{Manifest.permission.CAMERA},CAMERA_REQUEST);
            return;
        }
        permission(true);
    }
    void permission(boolean granted){
        UsbDevice d=pending;if(d==null)return;
        if(!granted){rejected("USB 视频需要相机权限，请在应用设置中允许");return;}
        if(!attached(d)){rejected("USB 设备已断开，请重新连接相机");return;}
        if(usb.hasPermission(d)){pending=null;launch(d);return;}
        Intent request=new Intent(PERMISSION).setPackage(a.getPackageName());
        PendingIntent result=PendingIntent.getBroadcast(a,d.getDeviceId(),request,
            PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        trace("申请 USB 权限");
        try{usb.requestPermission(d,result);}
        catch(RuntimeException error){rejected("无法请求 USB 权限，请重新插线");}
    }
    private void launch(UsbDevice device){
        if(active()||a.closed||a.isFinishing())return;
        if(device!=null&&UsbPtp.supports(device)&&a.direct.active()){a.toast("请先断开无线直连");return;}
        last="";
        Session s=new Session(device);current=s;
        if(device!=null)trace("已授权 "+s.source());
        a.viewBox.addView(s.view,2,new FrameLayout.LayoutParams(MATCH,MATCH));
        s.grade();a.refreshState();
    }
    void stop(){
        pending=null;
        Session s=current;
        if(s==null)return;
        s.logSpeed();
        if(s.device!=null)trace("监看结束 · "+s.fps+" fps · 收图 "+s.received+" 张");
        current=null;
        s.shutdown();
        if(propertySheet!=null)propertySheet.dismiss();
        if(sheet!=null)sheet.dismiss();
        if(s.lastJpeg!=null&&a.automatic&&!a.closed&&!a.isFinishing()&&!s.lastJpeg.equals(a.current))
            a.showFile(s.lastJpeg);
        else if(s.visible&&!a.closed&&!a.isFinishing())a.restorePhoto();
        if(a.current==null&&a.immersed)a.immersive();
        a.refreshState();
    }
    void destroy(){
        stop();
        if(sheet!=null)sheet.dismiss();
        if(toolsSheet!=null)toolsSheet.dismiss();
        a.unregisterReceiver(receiver);
    }

    private final class Session implements MonitorView.Listener, SonyPhotos.Sink, SonyLive.Sink, SonyUvc.Sink, UvcInput.Events {
        final UsbDevice device;
        final boolean remote;
        final MonitorView view;
        final int card=a.prefs.getInt("direct_slot",1);
        final boolean lastOnly=a.prefs.getBoolean("direct_latest",true);
        final ExecutorService decode=Executors.newSingleThreadExecutor();
        volatile boolean visible=true,captureChart;
        boolean compare,slide,hadFrames,bulkVideo;
        int received,fps,zeroSeconds,requested;
        volatile int width=1280,height=720;
        String state="连接中",warning="";
        volatile Surface output;
        volatile MjpegPreview video;
        SonyInfo camera;
        Runnable updateInfo;
        String bar="",side="";
        boolean exposureChanged;
        File lastJpeg;
        TextView receipt;
        final Runnable hideReceipt=()->{if(receipt!=null)receipt.setVisibility(View.GONE);};
        String speed="";
        int reports;
        UvcInput uvc;
        Session(UsbDevice d){
            device=d;remote=d!=null&&UsbPtp.supports(d);
            view=new MonitorView(a,this,remote);
            view.setContentDescription("实时监看，轻点隐藏工具，长按对比原色，左右滑动切换 LUT");
            view.setOnTouchListener(gestures());
        }
        public boolean stopped(){return a.closed||current!=this;}
        String source(){return remote?"USB 取景":device==null?"测试色卡":"USB 视频";}
        String caption(){
            String size=remote?width+"×"+height:video!=null&&video.sample==2?"4K→1080p":height+"p";
            String progress=fps>0?size+" · "+fps+" fps":!warning.isEmpty()?"等待画面":state;
            if(remote&&state.contains("正在接收"))progress="正在收图";
            else if(remote&&state.contains("已就绪")&&fps>0)progress+=" · 已就绪";
            if(remote&&state.startsWith("仅取景"))progress="仅取景 · "+fps+" fps";
            return source()+"  ·  "+progress+(received>0?"  ·  "+received+" 张":"");
        }
        String description(){
            if(video!=null)return state+" · 目标 "+requested+" fps\n预览 "+video.width+" × "+video.height+" · "+fps+" fps"
                +(speed.isEmpty()?"":"\n平均 "+speed)+(warning.isEmpty()?"":"\n"+warning);
            return source()+"   "+state+"\n"+(fps==0?"等待画面":width+" × "+height+"   "+fps+" fps")
                +(requested>0?"   目标 "+requested+" fps":"")+"   ·   收图 "+received+" 张"
                +(warning.isEmpty()?"":"\n"+warning);
        }
        void showReceipt(File file){
            if(receipt==null){
                receipt=a.pill("",BG,ACCENT,()->{});
                FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(WRAP,a.dp(42),Gravity.CENTER_HORIZONTAL|Gravity.TOP);
                p.topMargin=a.dp(68);
                a.viewBox.addView(receipt,p);
            }
            String text="已收到 "+received+" 张 JPEG  ·  点此回看";
            receipt.setText(text);
            a.action(receipt,text,()->{
                if(stopped())return;
                hideReceipt.run();
                if(a.immersed)a.immersive();
                a.review(file);
            });
            receipt.setVisibility(View.VISIBLE);
            a.main.removeCallbacks(hideReceipt);
            a.main.postDelayed(hideReceipt,2800);
        }
        void visible(boolean live){
            visible=live;compare=false;grade();
            view.setAlpha(live?1f:0f);
            view.setImportantForAccessibility(live?View.IMPORTANT_FOR_ACCESSIBILITY_YES:View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            a.refreshState();
        }
        void grade(){
            view.guides(guideMask());
            view.aids(compare?0:aidMask(),LEVELS[choice("threshold",3,LEVELS.length)],
                choice("peak_color",0,3),choice("sensitivity",1,3),
                compare?0:ASPECTS[choice("aspect",0,ASPECTS.length)]);
            if(remote)view.options(a.prefs.getBoolean("remote_af",true),!compare&&a.prefs.getBoolean("remote_detail",true));
            view.grade(a.renderLook,compare?0:a.amount);
            if(remote&&camera!=null)a.overlay.monitorChanged();
        }
        void fail(String reason){
            a.post(()->{
                if(stopped())return;
                if(device!=null)trace((remote?"Sony Remote 中断 · ":"UVC 中断 · ")+reason);
                last=reason;stop();a.toast(reason);
            });
        }
        public void error(String message){fail(message);}
        public void lost(){if(!stopped())fail("预览已释放，请重新连接 USB");}
        void logSpeed(){
            if(video==null)return;
            speed=video.stats(view.updates());
            if(!speed.isEmpty())trace("平均 "+speed+" · 当前预览 "+fps+" fps");
        }
        public void fps(int frames){
            if(stopped())return;
            fps=frames;
            if(video!=null){
                if(++reports%6==3)logSpeed();
                else speed=video.stats(view.updates());
            }
            if(remote&&visible&&++reports%8==3)trace("遥控取景 "+width+"x"+height+" · "+frames+" fps · 已收 "+received+" 张");
            if(frames>0){
                if(device!=null&&!hadFrames)trace("预览已收帧 "+width+"x"+height+" · "+frames+" fps");
                hadFrames=true;warning="";zeroSeconds=0;
            }
            else if(uvc!=null||bulkVideo){
                zeroSeconds++;
                if(zeroSeconds==4&&!hadFrames&&uvc!=null&&uvc.retryLower()){
                    state="尝试较低画质";trace("未收到首帧，尝试较低画质");
                }
                if(zeroSeconds>=9){
                    fail(bulkVideo?"MJPEG 直读未生成预览，请查看 USB 连接记录":
                         uvc.decoded()?"视频已解码，预览没有更新，请重新连接":
                         "未收到可解码画面，请查看 USB 连接记录");
                    return;
                }
            }
            refresh();
        }
        public void status(String message){
            a.post(()->{if(!stopped()){
                if(remote)trace("遥控 · "+message);
                state=message;refresh();
            }});
        }
        public void noFrame(String message){
            a.post(()->{if(!stopped()){trace(message);warning=message;refresh();a.toast(message);}});
        }
        public void ready(Surface surface){
            if(stopped())return;
            output=surface;
            if(remote){
                new Thread(this::watch,"FrameLUT-USB-Remote").start();
            }else if(device==null){
                state="本机生成";decode.execute(this::chart);
            }else{
                SonyUvc input=SonyUvc.find(device);
                if(input==null)uvc=new UvcInput(a,device,surface,target,this);
                else{
                    bulkVideo=true;
                    new Thread(()->{
                        try{input.watch(usb,device,target,this);}
                        catch(IOException e){
                            // A mode change can remove the USB device just after a read fails.
                            a.main.postDelayed(()->{
                                if(!stopped())fail(attached(device)?e.getMessage():"USB 设备已断开，切换规格后请重新连接");
                            },120);
                        }
                        catch(RuntimeException|OutOfMemoryError e){fail("MJPEG 直读失败 · "+e.getClass().getSimpleName());}
                    },"FrameLUT-Sony-UVC").start();
                }
            }
        }
        public void diagnostic(String stage){a.post(()->{if(!stopped())trace(stage);});}
        public void information(SonyInfo next){
            String nextBar=next.bar(),nextSide=next.side();
            a.post(()->{
                if(stopped())return;
                boolean gridChanged=camera==null||camera.gridOn()!=next.gridOn()||camera.gridKind()!=next.gridKind();
                boolean hudChanged=camera==null||!bar.equals(nextBar)||!side.equals(nextSide);
                if(gridChanged)
                    trace("机身参数 "+next.size()+" 项 · "+next.gridNote());
                if(camera==null||camera.get(SonyInfo.DRIVE)!=next.get(SonyInfo.DRIVE)||camera.get(SonyInfo.LOOK)!=next.get(SonyInfo.LOOK))
                    trace("机身状态 · "+next.modes());
                if(!exposureChanged&&!bar.isEmpty()&&!nextBar.isEmpty()&&!bar.equals(nextBar)){
                    trace("曝光参数已跟随 · "+bar.replace('\n',' ')+" → "+nextBar.replace('\n',' '));
                    exposureChanged=true;
                }
                camera=next;bar=nextBar;side=nextSide;
                if(gridChanged){
                    view.guides(guideMask());
                    if(guideChoices!=null)guideChoices.update();
                }
                if(updateInfo!=null)updateInfo.run();
                if(hudChanged)a.overlay.monitorChanged();
            });
        }
        public MjpegPreview preview(int w,int h,int rate){
            MjpegPreview p=new MjpegPreview(output,w,h,a.prefs.getBoolean("uvc_full4k",false),this::fail);
            video=p;
            a.post(()->{if(!stopped()){
                state="MJPEG 直读 "+w+" × "+h;
                trace(state+" · "+rate+" fps · 预览 "+p.width+"x"+p.height+" · "+p.workers+" 线程");
                requested=rate;format(p.width,p.height);zeroSeconds=0;refresh();
            }});
            return p;
        }
        public void mode(String format,int w,int h,int rate){
            a.post(()->{if(!stopped()){
                trace("选择 "+format+" "+w+"x"+h+" · "+rate+" fps");
                requested=rate;format(w,h);state="UVC · "+format;zeroSeconds=0;refresh();
            }});
        }
        public void failed(String reason){fail(reason);}
        private void watch(){
            try(UsbPtp wire=new UsbPtp(usb,device,this::diagnostic,()->!stopped()&&attached(device))){
                if(!stopped())new SonyPhotos(wire,this,new SonyLive(wire,this)).watch(card,lastOnly);
            }catch(IOException e){
                a.main.postDelayed(()->{
                    if(!stopped())fail(!attached(device)?"USB 设备已断开":e.getMessage()==null?"USB 连接中断":e.getMessage());
                },120);
            }
            catch(InterruptedException e){Thread.currentThread().interrupt();fail("USB 连接已结束");}
            catch(RuntimeException|OutOfMemoryError e){fail("无法读取 USB 相机，请检查遥控拍摄设置");}
        }
        public void received(String name,byte[] jpeg)throws IOException{
            if(stopped())return;
            SonyPhotos.verifyJpeg(jpeg);
            if(a.dir.getUsableSpace()<PhotoFtp.LIMIT*2L)throw new IOException("手机存储空间不足");
            File part=null;
            try{
                part=File.createTempFile("wired-",".part",a.dir);
                try(OutputStream out=new FileOutputStream(part)){out.write(jpeg);}
                if(stopped())return;
                File file=PhotoStore.publish(part,name);
                a.post(()->{if(!stopped()){
                    trace("遥控 · 已保存新 JPEG · "+file.length()+" 字节");
                    lastJpeg=file;
                    a.onDirectPhoto(file);
                    if(visible)showReceipt(file);
                }});
            }catch(IOException e){throw new IOException("手机保存 JPEG 失败，请检查存储空间",e);}
            finally{if(part!=null&&part.exists())part.delete();}
        }
        public boolean accepting(){return visible&&!stopped();}
        public void remoteSize(int w,int h){
            if(!stopped()){width=w;height=h;refresh();}
        }
        public void frame(byte[] data,int offset,int length){
            if(accepting())view.frame(data,offset,length);
        }
        void format(int w,int h){width=w;height=h;view.format(w,h);}
        void saveChart(Bitmap frame){
            File part=null;
            try{
                part=File.createTempFile("chart-",".part",a.dir);
                try(OutputStream out=new FileOutputStream(part)){
                    if(!frame.compress(Bitmap.CompressFormat.JPEG,95,out))throw new IOException();
                }
                File file;
                // Keep the capacity check and publication under the same lock
                // as a concurrent FTP transfer. A test shot must never evict a photo.
                synchronized(PhotoStore.class){
                    if(stopped())return;
                    File[] history=PhotoStore.history(a.dir);
                    long bytes=part.length();
                    for(File f:history)bytes+=f.length();
                    if(history.length>=PhotoStore.MAX_COUNT||bytes>PhotoStore.MAX_BYTES){
                        a.post(()->a.toast("缓存已满，为保留现有照片，未保存测试色卡"));
                        return;
                    }
                    file=PhotoStore.publish(part,"FrameLUT-Test-"+System.currentTimeMillis()+".jpg");
                }
                a.post(()->{
                    a.library.capture(file,"模拟拍照");
                    a.fillHistory();
                    if(stopped())return;
                    lastJpeg=file;received++;
                    a.review(file);
                    a.toast("模拟照片已加入照片库，点「监看」继续测试");
                });
            }catch(IOException|RuntimeException e){a.post(()->a.toast("测试照片保存失败，请检查剩余空间"));}
            finally{if(part!=null)part.delete();}
        }
        void chart(){
            Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
            int[] bars={0xffeeeeee,0xffeed241,0xff30d8df,0xff43bc6a,0xffdb4ba8,0xffea443a,0xff3464eb,0xff171719};
            long start=SystemClock.uptimeMillis();
            RectF star=new RectF();
            try{
                while(!stopped()){
                    if(!visible){Thread.sleep(100);continue;}
                    long time=SystemClock.uptimeMillis();
                    Bitmap shot=null;
                    if(captureChart){
                        captureChart=false;
                        try{shot=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);}
                        catch(OutOfMemoryError error){a.post(()->a.toast("内存不足，未拍摄测试照片"));}
                    }
                    Canvas c=shot==null?output.lockCanvas(null):new Canvas(shot);
                    try{
                        int w=c.getWidth(),h=c.getHeight();
                        for(int i=0;i<bars.length;i++){
                            paint.setColor(bars[i]);c.drawRect(i*w/8,0,(i+1)*w/8,h*.68f,paint);
                        }
                        // A Siemens star supplies sharp edges in every direction. A slow
                        // grey sweep crosses the exposure thresholds without a camera.
                        float r=h*.172f,cx=w*.5f,cy=h*.34f;
                        star.set(cx-r,cy-r,cx+r,cy+r);
                        paint.setColor(Color.WHITE);c.drawCircle(cx,cy,r+3,paint);
                        paint.setColor(Color.BLACK);
                        for(int i=0;i<36;i++)c.drawArc(star,i*10,5,true,paint);
                        int level=(int)Math.round(127.5+127.5*Math.sin((time-start)*Math.PI/3000));
                        paint.setColor(Color.rgb(level,level,level));
                        c.drawRect(w*.65f,h*.23f,w*.85f,h*.45f,paint);
                        paint.setColor(level<128?Color.WHITE:Color.BLACK);
                        paint.setTextSize(h*.05f);paint.setTextAlign(Paint.Align.CENTER);
                        c.drawText((level*100+127)/255+"%",w*.75f,h*.357f,paint);
                        paint.setTextAlign(Paint.Align.LEFT);
                        for(int i=0;i<16;i++){
                            paint.setColor(Color.rgb(i*17,i*17,i*17));c.drawRect(i*w/16,h*.68f,(i+1)*w/16,h*.82f,paint);
                        }
                        paint.setColor(0xff16171a);c.drawRect(0,h*.82f,w,h,paint);
                        paint.setColor(Color.WHITE);paint.setTextSize(h*.042f);
                        c.drawText("FrameLUT    /    LUT TEST    ·    720p",w*.045f,h*.92f,paint);
                        c.drawCircle(w*(.55f+.40f*((time-start)%3000/3000f)),h*.90f,h*.022f,paint);
                        if(shot!=null)saveChart(shot);
                    }finally{
                        if(shot==null)output.unlockCanvasAndPost(c);
                        else shot.recycle();
                    }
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
            a.main.removeCallbacks(hideReceipt);
            if(receipt!=null)a.viewBox.removeView(receipt);
            if(uvc!=null)uvc.close();
            if(video!=null)video.close();
            decode.shutdownNow();
            view.release();
            a.viewBox.removeView(view);
        }
    }
}
