package studio.framelut;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.view.*;
import android.widget.*;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

public final class MainActivity extends Panel implements ReceiverService.Ui,PhotoView.Events {
    static final int PICK_LUT=45,PICK_PHOTO=46;
    private static final String SCREEN_MODE="preview_orientation";
    final Handler main=new Handler(Looper.getMainLooper());
    final ExecutorService io=Executors.newSingleThreadExecutor();
    final ExecutorService imports=Executors.newSingleThreadExecutor();
    final ExecutorService colors=Executors.newSingleThreadExecutor();
    final ExecutorService thumbs=Executors.newSingleThreadExecutor();
    final Map<String,Look> looks=new LinkedHashMap<>();
    LookStore lookStore;
    final Map<String,View> lookItems=new LinkedHashMap<>();
    final Map<String,ImageView> lookImages=new LinkedHashMap<>();
    final Map<String,ImageView> recentViews=new LinkedHashMap<>();
    final android.util.LruCache<String,Bitmap> swatches=new android.util.LruCache<>(96);
    LibraryData library;
    LibraryDialog manager;
    LookCompare comparison;
    LookBubbles bubbles;
    PhotoShare sharing;
    final android.util.LruCache<String,Bitmap> icons=new android.util.LruCache<>(50);
    SharedPreferences prefs;
    LinearLayout recent,lookRow,empty;
    PreviewOverlay overlay;
    View emptyMark;
    HorizontalScrollView scroller;
    TextView status,strengthValue,emptyConnect;
    String photoLabel="尚无照片";
    DirectController direct;
    CableMonitor monitor;
    FrameLayout viewBox;
    PhotoView plane;
    SeekBar slider;
    Sheet connection;
    TextView host,password,pinAction,serviceButton,serviceHint,burstToggle;
    File dir,luts,current,pending,lastSeen;
    Bitmap original,rendered;
    volatile int loadSeq,renderSeq,thumbSeq,historySeq;
    int amount;
    boolean busy,waiting,automatic=true,burst,immersed,showSecret;
    boolean picking,loadingCatalogue=true;
    volatile boolean closed;
    Look chosen=Look.ORIGINAL,renderLook=Look.ORIGINAL,requestedLook;
    volatile int choiceSeq;
    String restoreId;
    Toast toast;
    final Runnable scheduledPreview=()->{
        if(!automatic||pending==null)return;
        File file=pending;pending=null;showFile(file);
    };
    final Runnable scheduledHistory=()->fillHistory();
    final Runnable updateHost=new Runnable(){
        public void run(){
            if(connection!=null&&connection.isShowing()){
                host.setText(ReceiverService.addresses());main.postDelayed(this,3500);
            }
        }
    };
    void toast(String message){
        if(closed)return;
        if(toast!=null)toast.cancel();
        toast=Toast.makeText(this,message,Toast.LENGTH_SHORT);toast.show();
    }
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        // Both orientations must be fullscreen for Android's fast rotation path.
        // Scope the request to the preview window, leaving system animation scales alone.
        WindowManager.LayoutParams preview=getWindow().getAttributes();
        preview.flags|=WindowManager.LayoutParams.FLAG_FULLSCREEN;
        preview.rotationAnimation=WindowManager.LayoutParams.ROTATION_ANIMATION_JUMPCUT;
        getWindow().setAttributes(preview);
        prefs=getSharedPreferences("settings",MODE_PRIVATE);
        // An absent preference was the old "follow system" setting. Use the device
        // sensors even if Android's auto-rotate switch is off. Keep manual choices.
        int orientation=prefs.getInt(SCREEN_MODE,ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
        if(orientation!=ActivityInfo.SCREEN_ORIENTATION_PORTRAIT&&orientation!=ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
            orientation=ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR;
        setRequestedOrientation(orientation);
        dir=PhotoStore.folder(this);
        luts=new File(getFilesDir(),"looks");luts.mkdirs();
        restoreId=prefs.getString("look","plain");
        burst=prefs.getBoolean("burst",true);
        lookStore=new LookStore(luts);
        looks.put(Look.ORIGINAL.id,Look.ORIGINAL);
        for(int k=0;k<4;k++){Look l=Look.preset(k);looks.put(l.id,l);}
        chosen=renderLook=looks.getOrDefault(restoreId,Look.ORIGINAL);
        library=new LibraryData(this);
        amount=library.strength(chosen);
        direct=new DirectController(this);
        monitor=new CableMonitor(this);
        buildScreen();
        fillLookBar();
        fillHistory();
        File[] items=PhotoStore.history(dir);
        if(items.length>0){lastSeen=ReceiverService.last;showFile(items[0],false);}
        refreshState();
        imports.execute(()->loadLooks(false));
        io.execute(()->ShareProvider.purge(this));
        if(state==null)monitor.usbIntent(getIntent());
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        if(monitor!=null)monitor.usbIntent(intent);
    }
    @Override public void dump(String prefix,FileDescriptor fd,PrintWriter out,String[] args){
        if(args!=null&&Arrays.asList(args).contains("framelut-usb")){
            if(monitor!=null)out.print(monitor.history());
            if(dir!=null){
                File[] files=PhotoStore.history(dir);
                out.println("FrameLUT cache="+files.length+" thumbnails="+recentViews.size()+" immersed="+immersed);
                for(int i=0;i<Math.min(4,files.length);i++)out.println("FrameLUT recent bytes="+files[i].length());
            }
            return;
        }
        if(args!=null&&Arrays.asList(args).contains("framelut-bubbles")){
            if(bubbles==null){out.println("FrameLUT bubbles closed");return;}
            Set<String> visible=new HashSet<>();
            bubbles.field.visibleIds(visible);
            int ready=0;
            for(String id:visible)if(swatches.get(id)!=null)ready++;
            out.println("FrameLUT bubbles loaded="+ready+"/"+visible.size()+" recommended="+bubbles.recommended.size());
            return;
        }
        super.dump(prefix,fd,out,args);
    }
    @Override protected void onStart(){
        super.onStart();
        ReceiverService.screen=this;
        File f=ReceiverService.last;
        updated(f!=null&&f.exists()&&!f.equals(lastSeen)?f:null);
    }
    @Override protected void onStop(){
        if(sharing!=null)sharing.cancel();
        monitor.stop();
        if(ReceiverService.screen==this)ReceiverService.screen=null;
        if(direct.active())direct.disconnect("应用已退到后台，请重新连接");
        super.onStop();
    }
    @Override protected void onDestroy(){
        monitor.destroy();
        closed=true;loadSeq++;renderSeq++;thumbSeq++;historySeq++;
        direct.close();
        if(manager!=null)manager.dismiss();
        if(comparison!=null)comparison.dismiss();
        if(bubbles!=null)bubbles.dismiss();
        if(connection!=null)connection.dismiss();
        main.removeCallbacksAndMessages(null);
        io.shutdown();imports.shutdownNow();colors.shutdownNow();thumbs.shutdownNow();
        super.onDestroy();
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
        super.onRequestPermissionsResult(code,permissions,results);
        if(code==CableMonitor.CAMERA_REQUEST)monitor.permission(results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED);
    }
    void post(Runnable r){if(!closed)main.post(()->{if(!closed)r.run();});}

    void buildScreen(){
        viewBox=new FrameLayout(this);
        viewBox.setBackgroundColor(BG);
        plane=new PhotoView(this,this);
        viewBox.addView(plane,new FrameLayout.LayoutParams(MATCH,MATCH));
        empty=group(true);empty.setGravity(Gravity.CENTER);
        viewBox.addView(empty,new FrameLayout.LayoutParams(MATCH,MATCH));
        emptyMark=add(empty,new Aperture(this),128,96,0);
        gap(empty,11);
        add(empty,label("开始看片",22,TEXT,true),WRAP,34,0);
        add(empty,label("从相机接收，或打开手机里的照片",13,MUTED,false),WRAP,29,0);
        gap(empty,17);
        emptyConnect=add(empty,pill("FTP 收图",BG,ACCENT,this::connectionPanel),160,44,0);
        gap(empty,5);
        add(empty,pill("打开本机照片",TEXT,0x00000000,()->pick(PICK_PHOTO)),160,41,0);
        status=label("",12,TEXT,true);pad(status,14,7);status.setBackground(box(0xd3292b30,18,0));
        FrameLayout.LayoutParams sp=new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.CENTER_HORIZONTAL|Gravity.BOTTOM);
        sp.bottomMargin=dp(12);viewBox.addView(status,sp);status.setVisibility(View.GONE);

        recent=group(false);
        scroller=new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setOnScrollChangeListener((v,x,y,prev,oldY)->scheduleLookIcons());
        scroller.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->scheduleLookIcons());
        lookRow=group(false);scroller.addView(lookRow);
        slider=new SeekBar(this);
        slider.setMax(100);slider.setProgress(amount);slider.setProgressTintList(ColorStateList.valueOf(ACCENT));
        slider.setThumbTintList(ColorStateList.valueOf(ACCENT));
        slider.setContentDescription("LUT 强度");
        strengthValue=label(amount+"%",13,ACCENT,false);
        strengthValue.setGravity(Gravity.CENTER_VERTICAL|Gravity.END);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int p,boolean user){
                amount=p;strengthValue.setText(p+"%");plane.amount(p);monitor.grade();
                if(user&&!waiting&&requestedLook==null)
                    library.edited(monitor.showing()?null:current,chosen,amount);
            }
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){}
        });
        overlay=new PreviewOverlay(this);
        setContentView(viewBox);
        responsive();
    }
    static class Aperture extends View {
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Aperture(Context c){super(c);}
        protected void onDraw(Canvas canvas){
            float s=getWidth()/128f;
            canvas.save();canvas.scale(s,s);
            p.setStrokeWidth(1.6f);p.setStyle(Paint.Style.STROKE);
            p.setColor(0xff494c52);canvas.drawRoundRect(9,10,119,86,13,13,p);
            p.setColor(ACCENT);p.setStrokeWidth(2.8f);p.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawArc(9,10,35,36,180,90,false,p);canvas.drawArc(93,60,119,86,0,90,false,p);
            p.setStrokeWidth(1.4f);p.setColor(0xffd6d8de);
            canvas.drawCircle(64,48,24,p);
            for(int i=0;i<6;i++){
                canvas.drawLine(64,24,76,48,p);canvas.rotate(60,64,48);
            }
            p.setStyle(Paint.Style.FILL);p.setColor(ACCENT);canvas.drawCircle(103,24,2.4f,p);
            canvas.restore();
        }
    }
    boolean landscape(){return getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;}
    void toggleOrientation(){
        int orientation=landscape()?ActivityInfo.SCREEN_ORIENTATION_PORTRAIT:
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
        prefs.edit().putInt(SCREEN_MODE,orientation).apply();
        setRequestedOrientation(orientation);
    }
    void followSensor(){
        prefs.edit().remove(SCREEN_MODE).apply();
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
        toast("已跟随手机传感器，无需开启系统自动旋转");
    }
    void toggleFollow(){
        automatic=!automatic;
        if(automatic){
            File[] fs=PhotoStore.history(dir);
            if(fs.length>0)showFile(fs[0],true);
        }else{main.removeCallbacks(scheduledPreview);pending=null;}
        refreshState();
    }
    @Override public void onConfigurationChanged(Configuration config){
        super.onConfigurationChanged(config);
        if(overlay!=null)responsive();
    }
    void responsive(){
        boolean wide=landscape();
        overlay.attach(wide);
        emptyMark.setVisibility(wide?View.GONE:View.VISIBLE);
        hideBars(getWindow());
    }
    @Override public void immersive(){
        immersed=!immersed;
        overlay.setVisible(!immersed,true);
    }
    @Override public boolean slideControls(float distance,boolean release){
        if(current==null&&!monitor.showing())return false;
        if(release){
            if(distance>=dp(14))immersed=!immersed;
            overlay.setVisible(!immersed,true);
        }else overlay.drag(distance);
        return true;
    }
    @Override public void onBackPressed(){if(immersed)immersive();else super.onBackPressed();}


    void connectionPanel(){
        if(connection!=null)return;
        connection=new Sheet("FTP 接收");
        Sheet dialog=connection;
        LinearLayout box=dialog.body;
        dialog.note("让相机连上手机热点，或让两台设备加入同一 Wi-Fi。");
        serviceHint=add(box,label("",13,OK,true),MATCH,WRAP,0);
        pad(serviceHint,0,6);
        serviceButton=add(box,pill("开始接收",BG,ACCENT,()->{
            if(ReceiverService.active)stopService(new Intent(this,ReceiverService.class));
            else{
                if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED&&!prefs.getBoolean("asked",false)){
                    prefs.edit().putBoolean("asked",true).apply();
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},88);
                }
                startForegroundService(new Intent(this,ReceiverService.class));
            }
        }),MATCH,44,0);
        gap(box,12);
        LinearLayout card=add(box,group(true),MATCH,WRAP,0);
        card.setBackground(box(BG,14,0));pad(card,14,10);
        host=detail(card,"主机地址",ReceiverService.addresses());
        detail(card,"端口","2121");
        detail(card,"用户","sony");
        showSecret=false;
        LinearLayout passRow=add(card,group(false),MATCH,46,0);
        add(passRow,label("FTP 密码",13,MUTED,false),70,MATCH,0);
        password=add(passRow,label("点击显示",14,ACCENT,true),0,MATCH,1);
        password.setGravity(Gravity.CENTER_VERTICAL|Gravity.END);
        ellipsis(password);
        gap(passRow,10);
        add(passRow,pill("修改密码",BG,ACCENT,this::editPassword),WRAP,36,0);
        action(password,"显示或隐藏相机连接密码",()->{
            showSecret=!showSecret;
            password.setText(showSecret?ReceiverService.secret(this):"点击显示");
            password.setSingleLine(!showSecret);
            password.setEllipsize(showSecret?null:android.text.TextUtils.TruncateAt.END);
            passRow.getLayoutParams().height=showSecret?WRAP:dp(46);
            passRow.setMinimumHeight(dp(46));
            password.setMaxLines(showSecret?16:1);
            password.requestLayout();
        });
        gap(card,3);
        pinAction=add(card,pill("",ACCENT,SOFT,this::editPin),MATCH,40,0);
        refreshPinButton();
        dialog.note("相机使用 FTP 密码或已启用的备用数字密码。FTP 明文传输，仅在可信网络开启。");
        gap(box,5);
        burstToggle=add(box,pill("",TEXT,SOFT,()->{
            burst=!burst;prefs.edit().putBoolean("burst",burst).apply();refreshState();
            if(!burst&&pending!=null){main.removeCallbacks(scheduledPreview);scheduledPreview.run();}
        }),MATCH,43,0);
        dialog.note("静默 0.8 秒后显示最新到达的照片，传输数量不变。");
        add(box,label("A7M5 设置",16,TEXT,true),MATCH,35,0);
        dialog.note("网络 → FTP传输 → FTP传输功能 → 服务器设置。填入上方参数，安全协议选关，被动模式选开。");
        dialog.note("打开 FTP功能 和 自动FTP传输，静态影像选全部。拍 RAW & JPEG 时，将 RAW+J/H传输目标 设为 JPEG和HEIF。");
        dialog.note("只想发一张时，改为仅保护。展开连拍组，选中单张后按 C3 保护。");
        dialog.dismissAction=()->{main.removeCallbacks(updateHost);connection=null;};
        dialog.show();refreshState();main.postDelayed(updateHost,3500);
    }
    void editPassword(){
        if(showSecret)password.performClick();
        LinearLayout body=group(true);
        body.setPadding(dp(22),dp(10),dp(22),dp(4));
        TextView hint=add(body,label("可自填 1 至 64 位数字、英文字母或半角符号。相机用户名仍为 sony。",14,MUTED,false),MATCH,WRAP,0);
        hint.setLineSpacing(dp(3),1);
        EditText entry=add(body,new EditText(this),MATCH,54,0);
        entry.setHint("输入新的 FTP 密码");
        entry.setSingleLine(true);
        entry.setTextColor(TEXT);entry.setTextSize(18);
        entry.setSaveEnabled(false);
        entry.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        entry.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        CheckBox visible=add(body,new CheckBox(this),MATCH,42,0);
        visible.setText("显示输入的密码");
        visible.setOnCheckedChangeListener((button,on)->{
            int pos=entry.getSelectionStart();
            entry.setTransformationMethod(on?null:android.text.method.PasswordTransformationMethod.getInstance());
            entry.setSelection(Math.max(0,Math.min(pos,entry.length())));
        });
        CheckBox disablePin=add(body,new CheckBox(this),MATCH,42,0);
        disablePin.setText("同时停用备用数字密码");
        disablePin.setChecked(true);
        if(prefs.getString(ReceiverService.PIN,"").isEmpty())disablePin.setVisibility(View.GONE);
        add(body,label("保存后，下次登录使用新密码。请同步更新相机的用户信息设置。建议用专用密码，不要复用手机解锁码。",12,MUTED,false),MATCH,WRAP,0);
        AlertDialog dialog=new Panel.Prompt(this).setTitle("修改 FTP 密码")
            .setView(body).setNegativeButton("取消",null).setPositiveButton("保存",null).create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        entry.requestFocus();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String value=entry.getText().toString();
            if(!PhotoFtp.validPassword(value)){
                entry.setError("请输入 1 至 64 位数字、英文字母或半角符号，不能全为空格");
                return;
            }
            SharedPreferences.Editor edit=prefs.edit().putString(ReceiverService.PASSWORD,value);
            if(disablePin.isChecked())edit.remove(ReceiverService.PIN);
            edit.apply();
            refreshPinButton();dialog.dismiss();
            toast("已保存，请在相机上同步更新 FTP 密码");
        });
    }
    void refreshPinButton(){
        String label=prefs.getString(ReceiverService.PIN,"").isEmpty()
                ?"设置备用数字密码":"备用数字密码已启用   ·   查看 / 修改";
        pinAction.setText(label);
        pinAction.setContentDescription(label);
    }
    void editPin(){
        if(showSecret)password.performClick();
        String old=prefs.getString(ReceiverService.PIN,"");
        LinearLayout body=group(true);
        body.setPadding(dp(22),dp(10),dp(22),dp(4));
        TextView hint=add(body,label("用下方数字或自填 6 至 12 位。相机用户仍填 sony，FTP 主密码仍可用。",14,MUTED,false),MATCH,WRAP,0);
        hint.setLineSpacing(dp(3),1);
        gap(body,10);
        LinearLayout entry=add(body,group(false),MATCH,56,0);
        EditText field=add(entry,new EditText(this),0,MATCH,1);
        field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        field.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(12)});
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setSingleLine(true);field.setSelectAllOnFocus(true);
        field.setTextColor(TEXT);field.setTextSize(21);field.setTypeface(Typeface.MONOSPACE);
        field.setText(old.isEmpty()?ReceiverService.randomPin():old);
        gap(entry,6);
        add(entry,pill("换一组",ACCENT,SOFT,()->{
            field.setText(ReceiverService.randomPin());field.setSelection(field.length());
        }),WRAP,36,0);
        gap(body,8);
        add(body,label("保存后用于新的 FTP 登录。连续输错 5 次，登录会暂停 30 秒。",12,MUTED,false),MATCH,WRAP,0);
        AlertDialog.Builder builder=new Panel.Prompt(this).setTitle("备用数字密码")
            .setView(body).setNegativeButton("取消",null)
            .setPositiveButton(old.isEmpty()?"启用":"保存",null);
        if(!old.isEmpty())builder.setNeutralButton("停用",(d,w)->{
            prefs.edit().remove(ReceiverService.PIN).apply();
            refreshPinButton();toast("新连接请使用 FTP 主密码");
        });
        AlertDialog dialog=builder.create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String value=field.getText().toString();
            if(!value.matches("[0-9]{6,12}")){field.setError("请填写 6 至 12 位数字");return;}
            prefs.edit().putString(ReceiverService.PIN,value).apply();
            refreshPinButton();
            dialog.dismiss();
            toast("备用数字密码已启用，FTP 主密码仍有效");
        });
    }
    TextView detail(LinearLayout card,String key,String value){
        LinearLayout line=add(card,group(false),MATCH,WRAP,0);
        line.setMinimumHeight(dp(35));
        add(line,label(key,13,MUTED,false),84,WRAP,0);
        TextView val=add(line,label(value,14,TEXT,true),0,WRAP,1);
        pad(val,0,7);val.setGravity(Gravity.CENTER_VERTICAL|Gravity.END);
        return val;
    }
    void openBubbles(boolean random){
        if(bubbles!=null)return;
        if(original==null||monitor.showing()){toast("请先打开或回看一张照片");return;}
        if(waiting||loadingCatalogue||requestedLook!=null){toast("请等照片和色表载入完成");return;}
        if(automatic)toggleFollow();
        bubbles=new LookBubbles(this,random);
        bubbles.show();
    }
    void openLibrary(boolean photos){
        if(manager!=null)return;
        manager=new LibraryDialog(this,photos);
        manager.show();
        if(!photos)updateLookIcons();
    }
    void dataChanged(){
        if(manager!=null)manager.scheduleUpdate();
    }
    void review(File file){
        if(!file.isFile()){toast("照片已从缓存移除");dataChanged();return;}
        monitor.review();
        automatic=false;main.removeCallbacks(scheduledPreview);pending=null;
        showFile(file,true);refreshState();
    }
    void guide(){
        Sheet d=new Sheet("看片操作");
        d.note("用一根 USB-C 线接相机，机身选「遥控拍摄/传输」和「目的地＋拍摄装置」，传 JPEG。点「USB → 遥控拍摄/控制」，授权后等就绪，再按机身快门。「仅拍摄装置」也可从卡上收图。");
        d.note("轻点照片或上下轻扫，隐藏或唤回悬浮工具。双击或双指缩放，放大后可拖动。");
        d.note("按住菜单栏的四点手柄拖动。轻点手柄变橙色，收起其他工具时仍保留这一栏。再点解除固定。「更多 → 恢复菜单栏布局」可重置位置和固定状态。");
        d.note("竖屏顶部是操作栏，底部可选照片、切换 LUT 和调强度。横屏时照片条在左侧，操作栏在右侧。");
        d.note("「工具」在竖屏右边、横屏上方，跟随照片和 LUT 条一起收起。点「试色」并排比较不同 LUT，点「辅助」查看监看工具。");
        d.note("点「气泡」根据场景推荐三款 LUT。拖动、捏合气泡，点选试色。点「随机」换一款，按住照片看原图，点「应用」才写入调色。长按「气泡」可直接随机试色。");
        d.note("每张照片单独记住 LUT 和强度。点「分享」可发送当前调色的 JPEG，也可在照片库长按照片，按顺序多选分享。");
        d.note("「保留」将照片和调色单独存到本机。点「工具 → 已保留的照片」可批量分享或导出，卸载应用会清除保留的文件。");
        d.note("点「横屏」或「竖屏」固定方向，长按恢复跟随手机传感器。系统自动旋转关闭时仍可四向转屏。");
        d.note("在照片上左右滑动切换 LUT，长按看原图。点「更多」可查看文件名和尺寸、打开本机照片或导入 LUT。");
        d.note("长按快捷栏中的 LUT 打开 LUT 库。长按库中的条目可拖到底部快捷栏，点按栏位可移出。");
        d.note("两个库在「搜索」左边可切换图标和列表，分别记住视图、分组、组内排序和收藏筛选。点「⋯」可指定风格。");
        d.note("查看旧照片时暂停跟随，点「↑ 最新」恢复。连拍收图按到达顺序显示。");
        d.note("支持 2–65 阶 .cube 和 .zip 色表包。每款 LUT 单独记忆强度，支持包内清单的建议强度。照片按 sRGB 预览。");
        d.note("本机仅缓存最近 48 张、最多 512 MB。清理缓存不会修改相机卡或系统相册。");
        d.note("保存预览会在相册 Pictures/FrameLUT 新建 JPEG，长边最高 2560 像素，不含原片 EXIF。");
        gap(d.body,8);
        add(d.body,pill("清空应用内的照片缓存",TEXT,SOFT,()->{
            new Panel.Prompt(this).setTitle("清空预览缓存？").setMessage("将清除应用内收到和导入的照片。相机储存卡、相册和 LUT 保持不变。")
              .setPositiveButton("清空",(di,w)->{d.dismiss();clearRecent();}).setNegativeButton("取消",null).show();
        }),MATCH,44,0);
        d.show();
    }
    void clearRecent(){
        if(ReceiverService.active||direct.active()||monitor.active()){toast("请先结束监看、断开相机或停止接收");return;}
        main.removeCallbacks(scheduledPreview);pending=null;
        loadSeq++;renderSeq++;thumbSeq++;historySeq++;
        current=null;original=null;rendered=null;lastSeen=null;ReceiverService.last=null;
        automatic=true;waiting=false;busy=false;
        for(File file:PhotoStore.history(dir))file.delete();
        icons.evictAll();plane.show(null,null,amount);empty.setVisibility(View.VISIBLE);
        swatches.evictAll();
        photoLabel="尚无照片";immersed=false;overlay.setVisible(true,false);
        fillLookBar();fillHistory();refreshState();
    }
    void onDirectPhoto(File file){
        monitor.photoReceived();
        library.capture(file,"相机直连");
        main.removeCallbacks(scheduledPreview);pending=null;
        main.removeCallbacks(scheduledHistory);fillHistory();
        // While live, load just the thumbnail. Grade the full still once the
        // user taps it or ends the session, instead of behind the live surface.
        if(automatic&&!(monitor.remote()&&monitor.showing()))showFile(file);
        refreshState();
    }
    void refreshState(){
        boolean on=ReceiverService.active, linked=ReceiverService.clients>0;
        int count=ReceiverService.received.get();
        String active=linked?"相机已连":"等待相机";
        boolean live=direct.active();
        emptyConnect.setText(on?"查看 FTP":"FTP 收图");
        boolean canSave=original!=null&&!waiting&&!busy&&requestedLook==null&&rendered!=null;
        overlay.updateActions(canSave);
        String state=waiting?"正在载入…":busy?"正在调色…":pending!=null?"已收到 "+count+" 张":!ReceiverService.error.isEmpty()&&on?ReceiverService.error:"";
        status.setText(state);status.setVisibility(state.isEmpty()||monitor.showing()?View.GONE:View.VISIBLE);
        if(on||live||monitor.active())getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if(connection!=null){
            serviceButton.setText(on?"停止接收":"开始接收");serviceButton.setContentDescription(serviceButton.getText());
            serviceButton.setBackground(box(on?SOFT:ACCENT,22,0));serviceButton.setTextColor(on?TEXT:BG);
            serviceHint.setTextColor(ReceiverService.error.isEmpty()?on?OK:MUTED:ACCENT);
            serviceHint.setText(!ReceiverService.error.isEmpty()?ReceiverService.error:on?active+"   ·   已收到 "+count+" 张":"接收未开启");
            burstToggle.setText("等连拍结束再显示     "+(burst?"已开启":"已关闭"));
            burstToggle.setContentDescription(burstToggle.getText());
        }
    }
    @Override public void updated(File f){
        if(f!=null){
            monitor.photoReceived();
            lastSeen=f;
            main.removeCallbacks(scheduledHistory);
            main.postDelayed(scheduledHistory,250);
            if(automatic){
                pending=f;
                main.removeCallbacks(scheduledPreview);
                main.postDelayed(scheduledPreview,burst?800:60);
            }
        }
        refreshState();
    }


    ImageView icon(){
        ImageView i=new ImageView(this);i.setScaleType(ImageView.ScaleType.CENTER_CROP);
        i.setBackground(box(SOFT,7,0));i.setClipToOutline(true);return i;
    }
    void fillHistory(){
        final int epoch=++historySeq;
        recent.removeAllViews();recentViews.clear();
        File[] history=PhotoStore.history(dir);
        library.prune(history);
        for(File f:history){
            FrameLayout frame=add(recent,new FrameLayout(this),54,54,0);pad(frame,3,3);
            ImageView image=icon();frame.addView(image,new FrameLayout.LayoutParams(MATCH,MATCH));
            frame.setBackground(box(0,10,f.equals(current)?ACCENT:0));
            frame.setSelected(f.equals(current));
            recentViews.put(f.getName(),image);
            action(frame,"查看 "+PhotoStore.label(f),()->review(f));
            String key=f.getName();
            Bitmap prior=icons.get(key);
            if(prior!=null)image.setImageBitmap(prior);
            else thumbs.execute(()->{
                if(epoch!=historySeq||closed)return;
                try{
                      Bitmap bit=PhotoStore.load(f,288);
                    icons.put(key,bit);
                    post(()->{if(epoch==historySeq)image.setImageBitmap(bit);});
                }catch(Exception ignored){}
            });
        }
        overlay.layoutHistory();
        dataChanged();
    }
    void markHistory(){
        for(Map.Entry<String,ImageView> e:recentViews.entrySet()){
            View frame=(View)e.getValue().getParent();
            boolean selected=current!=null&&e.getKey().equals(current.getName());
            frame.setBackground(box(0,10,selected?ACCENT:0));
            frame.setSelected(selected);
        }
        overlay.revealSelection();
    }
    void showFile(File file){showFile(file,false);}
    void showFile(File file,boolean reviewed){
        if(file==null)return;
        final int ticket=++loadSeq;
        renderSeq++;waiting=true;busy=false;slider.setEnabled(false);refreshState();
        io.execute(()->{
            if(ticket!=loadSeq||closed)return;
            try{
                Bitmap bit=PhotoStore.load(file,PhotoStore.LONG_EDGE);
                int[] dim=PhotoStore.dimensions(file);
                post(()->{
                    if(ticket!=loadSeq){bit.recycle();return;}
                    waiting=false;current=file;original=bit;rendered=null;
                    if(reviewed)library.viewed(file);
                    swatches.evictAll();
                    plane.show(bit,null,amount);empty.setVisibility(View.GONE);
                    photoLabel=PhotoStore.label(file)+"   ·   "+dim[0]+" × "+dim[1];
                    markHistory();
                    if(monitor.showing()){markLooks();renderCurrent();}else restorePhoto();
                    updateLookIcons();dataChanged();
                });
            }catch(Exception|OutOfMemoryError problem){
                post(()->{if(ticket==loadSeq){waiting=false;busy=false;toast("照片已过期或无法解码");markLooks();renderCurrent();refreshState();}});
            }
        });
    }
    void fillLookBar(){
        lookItems.clear();lookImages.clear();lookRow.removeAllViews();
        for(Look l:library.strip()){
            LinearLayout item=add(lookRow,group(true),66,78,0);
            FrameLayout frame=add(item,new FrameLayout(this),66,54,0);pad(frame,3,3);
            ImageView icon=icon();frame.addView(icon,new FrameLayout.LayoutParams(MATCH,MATCH));
            Bitmap cached=swatches.get(l.id);
            if(cached!=null||l.source==null)icon.setImageBitmap(cached!=null?cached:sample(l));
            lookImages.put(l.id,icon);lookItems.put(l.id,item);
            TextView title=add(item,label(l.name,11,TEXT,false),MATCH,23,0);
            title.setGravity(Gravity.CENTER);ellipsis(title);
            action(item,"选用 "+l.name,()->choose(l));
            item.setOnLongClickListener(v->{openLibrary(false);return true;});
            gap(lookRow,6);
        }
        overlay.layoutLooks();markLooks();updateLookIcons();
        scheduleLookIcons();
    }
    Bitmap sample(Look l){
        if(l.source!=null)return null; // populated by the thumbnail worker
        int w=120,h=92;
        int[] pixels=new int[w*h];
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            float t=y/92f;
            int c=Color.rgb((int)(72+196*t),(int)(141+60*t),(int)(177-75*t));
            if((x-76)*(x-76)+(y-31)*(y-31)<165)c=0xffffebc5;
            if(y>59+Math.sin(x*.056)*9-x*.068)c=0xff86695e;
            if(y>58+Math.sin(x*.062+2.2)*13+x*.085)c=0xff455362;
            if(y>75+Math.sin(x*.045-.8)*8)c=0xff263039;
            pixels[y*w+x]=c;
        }
        l.apply(pixels,pixels.length);
        return Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888);
    }
    private final Runnable refreshIcons=this::updateLookIcons;
    void scheduleLookIcons(){
        main.removeCallbacks(refreshIcons);
        main.postDelayed(refreshIcons,90);
    }
    // Drop off-screen bitmap references in both horizontal strips as well as
    // bounding the memory cache. A pinned look remains in the strip.
    void stripIds(HorizontalScrollView viewport,Map<String,ImageView> images,Set<String> ids){
        int start=viewport.getScrollX()-dp(90),end=viewport.getScrollX()+viewport.getWidth()+dp(90);
        int index=0;
        for(Map.Entry<String,ImageView> entry:images.entrySet()){
            ImageView image=entry.getValue();
            View tile=(View)image.getParent().getParent();
            if(tile.getWidth()==0?index<12:tile.getRight()>=start&&tile.getLeft()<=end)ids.add(entry.getKey());
            else image.setImageDrawable(null);
            index++;
        }
    }
    void updateLookIcons(){
        if(closed)return;
        final int ticket=++thumbSeq;
        Bitmap b=original;
        Set<String> ids=new LinkedHashSet<>();
        if(manager!=null&&!manager.photos){
            ids.addAll(manager.pageLookIds());
            manager.shelfLookIds(ids);
        }
        if(bubbles!=null)bubbles.field.visibleIds(ids);
        else stripIds(scroller,lookImages,ids);
        List<Look> list=new ArrayList<>();
        for(String id:ids){
            Look item=looks.get(id);
            if(item==null)continue;
            Bitmap cached=swatches.get(id);
            if(cached!=null)setLookIcon(id,cached);
            else list.add(item);
        }
        if(list.isEmpty())return;
        thumbs.execute(()->{
            if(ticket!=thumbSeq||closed)return;
            try{
                Bitmap tiny=null;
                if(b!=null){
                    int d=Math.min(b.getWidth(),b.getHeight());
                    int tw=200,th=154;
                    tiny=Bitmap.createBitmap(tw,th,Bitmap.Config.ARGB_8888);
                    int h=Math.max(1,d*th/tw),x=(b.getWidth()-d)/2,y=(b.getHeight()-h)/2;
                    new Canvas(tiny).drawBitmap(b,new Rect(x,y,x+d,y+h),new Rect(0,0,tw,th),new Paint(Paint.FILTER_BITMAP_FLAG));
                }
                for(Look l:list){
                    if(ticket!=thumbSeq||closed)return;
                    Look table;
                    try{table=lookStore.resolve(l);}catch(IOException bad){continue;}
                    Bitmap icon=tiny==null?sample(table):PhotoStore.render(tiny,table,()->ticket!=thumbSeq||closed);
                    if(icon==null)return;
                    post(()->{
                        if(ticket!=thumbSeq||looks.get(l.id)!=l)return;
                        swatches.put(l.id,icon);
                        setLookIcon(l.id,icon);
                    });
                }
            }catch(OutOfMemoryError low){post(()->swatches.evictAll());}
        });
    }
    private void setLookIcon(String id,Bitmap icon){
        ImageView target=lookImages.get(id);
        if(target!=null)target.setImageBitmap(icon);
        if(manager!=null)manager.swatch(id,icon);
        if(bubbles!=null)bubbles.field.swatch(id,icon);
    }
    void markLooks(){
        monitor.grade();
        for(Map.Entry<String,View> entry:lookItems.entrySet()){
            boolean on=entry.getKey().equals(chosen.id);
            LinearLayout item=(LinearLayout)entry.getValue();
            item.getChildAt(0).setBackground(box(0,10,on?ACCENT:0));
            ((TextView)item.getChildAt(1)).setTextColor(on?ACCENT:MUTED);
            item.setSelected(on);
            if(on)scroller.post(()->{
                int x=item.getLeft(),width=scroller.getWidth();
                if(x<scroller.getScrollX()||x+item.getWidth()+dp(9)>scroller.getScrollX()+width)
                    scroller.smoothScrollTo(Math.max(0,x-width/2+item.getWidth()/2),0);
            });
        }
        boolean enabled=chosen!=Look.ORIGINAL&&!waiting&&requestedLook==null;
        slider.setEnabled(enabled);slider.setAlpha(enabled?1f:.32f);
        strengthValue.setAlpha(enabled?1f:.4f);
    }
    void restorePhoto(){
        if(current==null||waiting)return;
        LibraryData.Grade saved=library.grade(current);
        if(saved==null){
            toast("这张照片的 LUT 不可用，预览已切回原图");
            selectLook(Look.ORIGINAL,0,false);
        }else selectLook(saved.look,saved.amount,false);
    }
    void choose(Look l){choose(l,l==chosen?amount:library.strength(l));}
    void choose(Look l,int level){
        if(waiting){toast("请等照片载入完成");return;}
        selectLook(l,level,true);
    }
    private void selectLook(Look l,int level,boolean record){
        final int request=++choiceSeq;
        // Bind the edit to the visible still, never to the previous frame under live view.
        if(record)library.edited(monitor.showing()?null:current,l,level);
        requestedLook=l;
        Look ready=lookStore.cached(l);
        if(ready!=null){applyLook(l,ready,level,record);return;}
        slider.setEnabled(false);refreshState();
        colors.execute(()->{
            if(closed||request!=choiceSeq)return;
            try{
                Look table=lookStore.resolve(l);
                post(()->{if(request==choiceSeq)applyLook(l,table,level,record);});
            }catch(IOException|RuntimeException|OutOfMemoryError failed){
                post(()->{if(request==choiceSeq){
                    applyLook(Look.ORIGINAL,Look.ORIGINAL,0,false);
                    toast("无法加载 LUT · "+l.name+"，预览已切回原图");
                }});
            }
        });
    }
    private void applyLook(Look l,Look table,int level,boolean record){
        requestedLook=null;
        chosen=l;renderLook=table;
        slider.setProgress(level);
        if(record)library.selected(l);
        markLooks();renderCurrent();
    }
    void removeLook(Look l){
        if(requestedLook==l){choiceSeq++;requestedLook=null;}
        looks.remove(l.id);lookStore.drop(l);
    }
    @Override public void moveLook(int by){
        List<Look> strip=library.strip();
        int cur=Math.max(0,strip.indexOf(requestedLook!=null?requestedLook:chosen));
        choose(strip.get((cur+by+strip.size())%strip.size()));
    }
    void renderCurrent(){
        final int ticket=++renderSeq;
        if(original==null||waiting)return;
        Bitmap src=original;
        Look look=renderLook;
        if(look==Look.ORIGINAL){
            rendered=src;busy=false;plane.show(src,src,amount);refreshState();return;
        }
        busy=true;refreshState();
        colors.execute(()->{
            if(ticket!=renderSeq||closed)return;
            try{
                Bitmap result=PhotoStore.render(src,look,()->ticket!=renderSeq||closed);
                if(result!=null)post(()->{
                    if(ticket!=renderSeq)return;
                    rendered=result;busy=false;
                    plane.show(src,result,amount);refreshState();
                });
            }catch(OutOfMemoryError|RuntimeException e){
                post(()->{if(ticket==renderSeq){toast("内存不足，已切回原图");choose(Look.ORIGINAL);}});
            }
        });
    }


    void pick(int code){
        Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType(code==PICK_PHOTO?"image/*":"*/*");
        if(code==PICK_LUT)pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
        try{startActivityForResult(pick,code);}catch(ActivityNotFoundException e){toast("系统文件选择器不可用");}
    }
    String displayName(Uri uri,String fallback){
        try(Cursor cursor=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(cursor!=null&&cursor.moveToFirst()&&cursor.getString(0)!=null)return cursor.getString(0);
        }catch(Exception ignored){}
        return fallback;
    }
    @Override protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(result!=RESULT_OK||data==null)return;
        if(code==PICK_LUT){
            ClipData batch=data.getClipData();
            Uri single=data.getData();
            if(batch==null&&single==null)return;
            toast(batch==null?"正在导入 LUT…":"正在导入 "+batch.getItemCount()+" 个文件");
            imports.execute(()->importLooks(batch,single));
            return;
        }
        if(data.getData()==null)return;
        Uri uri=data.getData();
        if(!"content".equals(uri.getScheme())){toast("请从系统文件中选择");return;}
        if(code==PICK_PHOTO)io.execute(()->importPhoto(uri));
    }
    void importPhoto(Uri uri){
        File temp=null;
        try{
            String name=displayName(uri,"Local.jpg");
            temp=File.createTempFile("local-",".part",dir);
            PhotoStore.copy(getContentResolver().openInputStream(uri),temp,PhotoFtp.LIMIT);
            File file=PhotoStore.publish(temp,name);
            post(()->{
                library.capture(file,"本机导入");
                main.removeCallbacks(scheduledPreview);pending=null;
                automatic=!ReceiverService.active;
                fillHistory();showFile(file);
            });
        }catch(Exception problem){post(()->toast("导入失败，请选用 64 MB 内的照片"));}
        finally{if(temp!=null&&temp.exists())temp.delete();}
    }
    void restoreParkPack(){
        if(loadingCatalogue){toast("正在载入色表，请稍后重试");return;}
        loadingCatalogue=true;
        toast("正在检查中式公园 · 早八…");
        imports.execute(()->loadLooks(true));
    }
    // This runs before picker imports on the same executor. The completion flag
    // lets removed looks stay removed, and interrupted installs resume by digest.
    void loadLooks(boolean restore){
        LookPack pack=new LookPack(lookStore);
        boolean provision=restore||!prefs.getBoolean("park_morning_v1",false);
        if(provision){
            File temp=null;
            try{
                temp=lookStore.stagingFile();
                PhotoStore.copy(getAssets().open("park-morning-10.zip"),temp,LookPack.ZIP_LIMIT);
                pack.read(temp);
                library.packStrengths(pack.strengths);
            }catch(IOException|RuntimeException|OutOfMemoryError e){
                pack.failed("内置色表包读取失败");
            }finally{if(temp!=null)temp.delete();}
        }
        List<Look> extra=lookStore.list();
        post(()->{
            loadingCatalogue=false;
            // Preserve existing object identities when restoring a removed pack.
            for(Look item:extra)if(item.source.isFile())looks.putIfAbsent(item.id,item);
            if(provision){
                for(Look item:pack.members){
                    Look look=looks.get(item.id);
                    if(look!=null&&!library.onShelf(look.id))library.place(look,library.pinned().size());
                }
                boolean complete=pack.members.size()==10&&pack.failures==0;
                if(complete)prefs.edit().putBoolean("park_morning_v1",true).apply();
                if(!complete)toast("内置色表未全部载入，可在工具中重新添加");
                else if(restore)toast("中式公园 · 早八的 10 款 LUT 已加入快捷栏");
            }
            Look saved=looks.get(restoreId);
            if(!restore&&saved!=null&&saved.source!=null&&requestedLook==null&&current==null&&!waiting)
                selectLook(saved,library.strength(saved),false);
            fillLookBar();dataChanged();
        });
    }
    void importLooks(ClipData batch,Uri single){
        int total=batch==null?1:batch.getItemCount();
        LookPack pack=new LookPack(lookStore);
        long update=SystemClock.uptimeMillis();
        for(int i=0;i<total&&!closed;i++){
            Uri uri=batch==null?single:batch.getItemAt(i).getUri();
            try{importLook(uri,pack);}
            catch(Exception|OutOfMemoryError bad){
                pack.failed(bad instanceof IOException&&bad.getMessage()!=null?bad.getMessage():"读取 LUT 失败");
            }
            if(i+1<total&&SystemClock.uptimeMillis()-update>5000){
                int done=i+1;update=SystemClock.uptimeMillis();
                post(()->toast("正在导入 LUT · "+done+" / "+total));
            }
        }
        library.packStrengths(pack.strengths);
        post(()->{
            if(!pack.saved.isEmpty()){
                for(Look item:pack.saved)looks.put(item.id,item);
                if(manager==null){
                    if(pack.saved.size()==1&&total==1)choose(pack.saved.get(0));
                    else if(hasWindowFocus())openLibrary(false);
                }else dataChanged();
            }
            toast(pack.summary());
        });
    }
    void importLook(Uri uri,LookPack pack)throws IOException{
        if(uri==null||!"content".equals(uri.getScheme()))throw new IOException("请从系统文件中选择");
        String name=displayName(uri,"Custom.cube");
        String ext=name.toLowerCase(Locale.ROOT);
        boolean zip=ext.endsWith(".zip");
        if(!zip&&!ext.endsWith(".cube"))throw new IOException("请选用 .cube 或 .zip 文件");
        File temp=lookStore.stagingFile();
        try{
            PhotoStore.copy(getContentResolver().openInputStream(uri),temp,zip?LookPack.ZIP_LIMIT:LookStore.FILE_LIMIT);
            if(zip)pack.read(temp);
            else pack.saved.add(lookStore.install(temp,name));
        }finally{if(temp.exists())temp.delete();}
    }
    void export(){
        if(waiting||busy||requestedLook!=null||original==null||rendered==null||picking)return;
        Bitmap start=original,end=rendered;
        int level=amount;
        picking=true;
        io.execute(()->{
            ContentResolver resolver=getContentResolver();
            Uri item=null;
            try{
                Bitmap image=start;
                if(level==100)image=end;
                else if(level>0&&end!=start){
                    Bitmap merged=start.copy(Bitmap.Config.ARGB_8888,true);
                    Paint paint=new Paint();paint.setAlpha((level*255+50)/100);
                    new Canvas(merged).drawBitmap(end,0,0,paint);
                    image=merged;
                }
                String name="FrameLUT_"+new SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.ROOT).format(new Date())+".jpg";
                ContentValues cv=new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME,name);
                cv.put(MediaStore.Images.Media.MIME_TYPE,"image/jpeg");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FrameLUT");
                cv.put(MediaStore.Images.Media.IS_PENDING,1);
                item=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,cv);
                if(item==null)throw new IOException();
                try(OutputStream stream=resolver.openOutputStream(item)){
                    if(stream==null||!image.compress(Bitmap.CompressFormat.JPEG,95,stream))throw new IOException();
                }
                cv.clear();cv.put(MediaStore.Images.Media.IS_PENDING,0);
                if(resolver.update(item,cv,null,null)!=1)throw new IOException();
                post(()->toast("已保存到相册 FrameLUT"));
            }catch(Exception|OutOfMemoryError e){
                if(item!=null)try{resolver.delete(item,null,null);}catch(Exception ignored){}
                post(()->toast("保存失败，请检查剩余空间"));
            }finally{post(()->picking=false);}
        });
    }
}
