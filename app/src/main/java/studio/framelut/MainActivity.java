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
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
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
    final ExecutorService colors=Executors.newSingleThreadExecutor();
    final ExecutorService thumbs=Executors.newSingleThreadExecutor();
    final List<Look> looks=new ArrayList<>();
    final Map<String,View> lookItems=new LinkedHashMap<>();
    final Map<String,ImageView> lookImages=new LinkedHashMap<>();
    final Map<String,ImageView> recentViews=new LinkedHashMap<>();
    final Map<String,Bitmap> swatches=new HashMap<>();
    LibraryData library;
    LibraryDialog manager;
    static final int MAX_IMPORTS=48;
    final android.util.LruCache<String,Bitmap> icons=new android.util.LruCache<>(50);
    SharedPreferences prefs;
    LinearLayout root,header,body,meta,recent,lookRow,controls,editing,empty,mix;
    LandscapeOverlay overlay;
    ScrollView toolsPane;
    View emptyMark;
    HorizontalScrollView timeline,scroller;
    TextView connect,connectionMini,filename,follow,status,strengthValue,editName,save,emptyConnect;
    TextView directButton,rotate;
    DirectController direct;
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
    boolean picking;
    volatile boolean closed;
    Look chosen=Look.ORIGINAL;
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
        amount=prefs.getInt("amount",100);
        burst=prefs.getBoolean("burst",true);
        looks.add(Look.ORIGINAL);
        for(int k=0;k<4;k++)looks.add(Look.preset(k));
        for(Look l:looks)if(l.id.equals(restoreId))chosen=l;
        library=new LibraryData(this);
        direct=new DirectController(this);
        buildScreen();
        fillLookBar();
        fillHistory();
        File[] items=PhotoStore.history(dir);
        if(items.length>0){lastSeen=ReceiverService.last;showFile(items[0],false,false);}
        refreshState();
        io.execute(this::loadLooks);
    }
    @Override protected void onStart(){
        super.onStart();
        ReceiverService.screen=this;
        File f=ReceiverService.last;
        updated(f!=null&&f.exists()&&!f.equals(lastSeen)?f:null);
    }
    @Override protected void onStop(){
        if(ReceiverService.screen==this)ReceiverService.screen=null;
        if(direct.active())direct.disconnect("应用已退到后台，请重新连接");
        super.onStop();
    }
    @Override protected void onDestroy(){
        closed=true;loadSeq++;renderSeq++;thumbSeq++;historySeq++;
        direct.close();
        if(manager!=null)manager.dismiss();
        if(connection!=null)connection.dismiss();
        main.removeCallbacksAndMessages(null);
        io.shutdown();colors.shutdownNow();thumbs.shutdownNow();
        super.onDestroy();
    }
    void post(Runnable r){if(!closed)main.post(()->{if(!closed)r.run();});}

    void buildScreen(){
        root=group(true);root.setBackgroundColor(BG);
        header=add(root,group(false),MATCH,54,0);pad(header,16,0);
        ImageView mark=add(header,new ImageView(this),33,33,0);
        mark.setImageResource(R.drawable.mark);
        gap(header,5);
        add(header,label("Frame",21,TEXT,true),WRAP,MATCH,0);
        add(header,label("LUT",21,ACCENT,true),WRAP,MATCH,0);
        gap(header,8);
        connectionMini=add(header,label("",11,MUTED,false),0,MATCH,1);
        ellipsis(connectionMini);
        directButton=add(header,pill("相机直连",ACCENT,SOFT,direct::open),WRAP,36,0);
        gap(header,6);
        connect=add(header,pill("FTP",TEXT,SOFT,this::connectionPanel),WRAP,36,0);
        body=add(root,group(true),MATCH,0,1);
        viewBox=add(body,new FrameLayout(this),MATCH,0,1);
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

        rotate=pill("横屏",TEXT,SOFT,this::toggleOrientation);
        rotate.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.rotate,0,0,0);
        rotate.setCompoundDrawablePadding(dp(5));
        GradientDrawable chip=box(0xe11b1e22,18,0);
        chip.setStroke(dp(1),0x35ffffff);
        rotate.setBackground(new InsetDrawable(chip,0,dp(6),0,dp(6)));
        pad(rotate,12,0);
        rotate.setOnLongClickListener(v->{
            prefs.edit().remove(SCREEN_MODE).apply();
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
            toast("已跟随手机传感器，无需开启系统自动旋转");
            return true;
        });
        FrameLayout.LayoutParams corner=new FrameLayout.LayoutParams(WRAP,dp(48),Gravity.TOP|Gravity.END);
        corner.topMargin=dp(6);corner.setMarginEnd(dp(12));
        viewBox.addView(rotate,corner);

        toolsPane=add(body,new ScrollView(this),MATCH,WRAP,0);
        toolsPane.setVerticalScrollBarEnabled(false);
        LinearLayout tools=group(true);
        toolsPane.addView(tools,new ScrollView.LayoutParams(MATCH,WRAP));
        meta=add(tools,group(false),MATCH,38,0);pad(meta,15,0);
        TextView album=add(meta,pill("照片库",ACCENT,Color.TRANSPARENT,()->openLibrary(true)),WRAP,MATCH,0);
        pad(album,0,0);gap(meta,10);
        filename=add(meta,label("尚无照片",12,MUTED,false),0,MATCH,1);ellipsis(filename);
        follow=add(meta,pill("跟随最新",OK,0x00000000,()->{
            automatic=!automatic;
            if(automatic){
                File[] fs=PhotoStore.history(dir);
                if(fs.length>0)showFile(fs[0],true,false);
            }else{main.removeCallbacks(scheduledPreview);pending=null;}
            refreshState();
        }),WRAP,34,0);
        timeline=add(tools,new HorizontalScrollView(this),MATCH,58,0);
        timeline.setHorizontalScrollBarEnabled(false);
        recent=group(false);pad(recent,14,2);timeline.addView(recent);
        editing=add(tools,group(true),MATCH,WRAP,0);editing.setBackgroundColor(PANEL);
        LinearLayout title=add(editing,group(false),MATCH,42,0);pad(title,15,0);
        editName=add(title,label("原图",15,TEXT,true),0,MATCH,1);ellipsis(editName);
        add(title,pill("LUT 库",ACCENT,Color.TRANSPARENT,()->openLibrary(false)),WRAP,38,0);
        add(title,pill("＋ 导入",TEXT,SOFT,()->pick(PICK_LUT)),WRAP,34,0);
        scroller=add(editing,new HorizontalScrollView(this),MATCH,81,0);
        scroller.setHorizontalScrollBarEnabled(false);
        lookRow=group(false);pad(lookRow,12,0);scroller.addView(lookRow);
        mix=add(editing,group(false),MATCH,42,0);pad(mix,17,0);
        add(mix,label("强度",13,TEXT,false),WRAP,MATCH,0);
        slider=add(mix,new SeekBar(this),0,MATCH,1);
        slider.setMax(100);slider.setProgress(amount);slider.setProgressTintList(ColorStateList.valueOf(ACCENT));
        slider.setThumbTintList(ColorStateList.valueOf(ACCENT));
        slider.setContentDescription("LUT 强度");
        strengthValue=add(mix,label(amount+"%",13,TEXT,false),46,MATCH,0);
        strengthValue.setGravity(Gravity.CENTER_VERTICAL|Gravity.END);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int p,boolean user){
                amount=p;strengthValue.setText(p+"%");plane.amount(p);
                prefs.edit().putInt("amount",amount).apply();
            }
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){}
        });
        controls=add(editing,group(false),MATCH,60,0);pad(controls,14,6);
        add(controls,pill("打开照片",TEXT,SOFT,()->pick(PICK_PHOTO)),0,42,1);
        gap(controls,9);
        add(controls,pill("使用说明",TEXT,SOFT,this::guide),0,42,1);
        gap(controls,9);
        save=add(controls,pill("保存预览",BG,ACCENT,this::export),0,42,1.1f);
        overlay=new LandscapeOverlay(this);
        setContentView(root);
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
    @Override public void onConfigurationChanged(Configuration config){
        super.onConfigurationChanged(config);
        if(overlay==null)return;
        responsive();
    }
    void responsive(){
        boolean wide=landscape();
        String target=wide?"竖屏":"横屏";
        rotate.setText(target);
        rotate.setContentDescription("切换到"+target+"，长按跟随手机传感器");
        rotate.setVisibility(immersed||wide?View.GONE:View.VISIBLE);
        overlay.attach(wide);
        emptyMark.setVisibility(wide?View.GONE:View.VISIBLE);
        header.setVisibility(immersed||wide?View.GONE:View.VISIBLE);
        toolsPane.setVisibility(immersed||wide?View.GONE:View.VISIBLE);
        updateHistoryVisibility();
        if(immersed||wide)getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        else getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
    }
    // Receiving a photo only updates content. It must not reconfigure the window,
    // reattach controls or reveal an overlay the photographer has hidden.
    void updateHistoryVisibility(){
        meta.setVisibility(immersed||current==null?View.GONE:View.VISIBLE);
        timeline.setVisibility(immersed||overlay.active||recentViews.size()<2?View.GONE:View.VISIBLE);
    }
    @Override public void immersive(){
        immersed=!immersed;
        if(overlay.active)overlay.setVisible(!immersed,true);else responsive();
    }
    @Override public boolean slideControls(float distance,boolean release){
        if(!overlay.active)return false;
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
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("修改 FTP 密码")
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
        AlertDialog.Builder builder=new AlertDialog.Builder(this).setTitle("备用数字密码")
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
        automatic=false;main.removeCallbacks(scheduledPreview);pending=null;
        showFile(file,true,false);refreshState();
    }
    void guide(){
        Sheet d=new Sheet("看片操作");
          d.note("点「横屏」或「竖屏」固定方向，长按恢复跟随手机传感器。系统自动旋转关闭时仍可四向转屏。轻点照片可唤回隐藏的按钮。");
          d.note("横屏时左侧选照片，底部选 LUT、调强度。上下轻扫画面或轻点可隐藏、唤回工具。");
        d.note("轻点照片进入全屏，再点一次返回。双击或双指缩放，放大后可拖动。");
          d.note("左右滑动切换快捷栏里的 LUT，长按照片看原图。长按 LUT 打开 LUT 库，拖到底部快捷栏，点按栏位可移出。");
          d.note("两个库在「搜索」左边可切换图标和列表，分别记住视图、分组、组内排序和收藏筛选。点「⋯」可指定风格。");
        d.note("点胶片条看旧照片时暂停跟随，点“回到最新”恢复。连拍收图按到达顺序显示。");
        d.note("支持 2–65 阶 .cube。照片按 sRGB 预览，建议使用适合普通 JPEG 的 LUT。");
        d.note("本机仅缓存最近 48 张、最多 512 MB。清理缓存不会修改相机卡或系统相册。");
        d.note("保存预览会在相册 Pictures/FrameLUT 新建 JPEG，长边最高 2560 像素，不含原片 EXIF。");
        gap(d.body,8);
        add(d.body,pill("清空应用内的照片缓存",TEXT,SOFT,()->{
            new AlertDialog.Builder(this).setTitle("清空预览缓存？").setMessage("将清除应用内收到和导入的照片。相机储存卡、相册和 LUT 保持不变。")
              .setPositiveButton("清空",(di,w)->{d.dismiss();clearRecent();}).setNegativeButton("取消",null).show();
        }),MATCH,44,0);
        d.show();
    }
    void clearRecent(){
        if(ReceiverService.active||direct.active()){toast("请先断开相机或停止接收");return;}
        main.removeCallbacks(scheduledPreview);pending=null;
        loadSeq++;renderSeq++;thumbSeq++;historySeq++;
        current=null;original=null;rendered=null;lastSeen=null;ReceiverService.last=null;
        automatic=true;waiting=false;busy=false;
        for(File file:PhotoStore.history(dir))file.delete();
        icons.evictAll();plane.show(null,null,amount);empty.setVisibility(View.VISIBLE);
        swatches.clear();
        fillLookBar();fillHistory();refreshState();updateHistoryVisibility();
    }
    void onDirectPhoto(File file){
        LibraryData.received(this,file,"相机直连");
        main.removeCallbacks(scheduledPreview);pending=null;
        main.removeCallbacks(scheduledHistory);fillHistory();
        if(automatic)showFile(file);
        refreshState();
    }
    void refreshState(){
        boolean on=ReceiverService.active, linked=ReceiverService.clients>0;
        int count=ReceiverService.received.get();
        String active=linked?"相机已连":"等待相机";
        boolean live=direct.active();
        String directLabel=live?(direct.ready()?"直连 "+direct.count:"连接中"):"相机直连";
        directButton.setText(directLabel);directButton.setContentDescription(directLabel);
        directButton.setTextColor(direct.ready()?OK:ACCENT);
        connect.setText(on?"● FTP":"FTP");connect.setContentDescription(on?"FTP "+active:"FTP 接收");
        connect.setTextColor(on?OK:TEXT);
        connect.setBackground(box(on?0xff1c342d:SOFT,20,0));
        connectionMini.setText(on&&!live?"收到 "+count+" 张":"");
        emptyConnect.setText(on?"查看 FTP":"FTP 收图");
        follow.setText(automatic?"●  跟随最新":"回到最新");
        follow.setTextColor(automatic?OK:ACCENT);
        follow.setContentDescription(follow.getText());
        boolean canSave=original!=null&&!waiting&&!busy&&rendered!=null;
        save.setEnabled(canSave);save.setAlpha(canSave?1f:.45f);
        overlay.updateActions();
        String state=waiting?"正在载入…":busy?"正在调色…":pending!=null?"已收到 "+count+" 张":!ReceiverService.error.isEmpty()&&on?ReceiverService.error:"";
        status.setText(state);status.setVisibility(state.isEmpty()?View.GONE:View.VISIBLE);
        if(on||live)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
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
        updateHistoryVisibility();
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
    void showFile(File file){showFile(file,false,true);}
    void showFile(File file,boolean reviewed,boolean fresh){
        if(file==null)return;
        final int ticket=++loadSeq;
        renderSeq++;waiting=true;busy=false;refreshState();
        io.execute(()->{
            if(ticket!=loadSeq||closed)return;
            try{
                Bitmap bit=PhotoStore.load(file,PhotoStore.LONG_EDGE);
                int[] dim=PhotoStore.dimensions(file);
                post(()->{
                    if(ticket!=loadSeq)return;
                    waiting=false;current=file;original=bit;rendered=null;
                    if(reviewed)library.viewed(file);
                    if(fresh)library.rememberLook(file,chosen);
                    swatches.clear();
                    plane.show(bit,null,amount);empty.setVisibility(View.GONE);
                    filename.setText(PhotoStore.label(file)+"   ·   "+dim[0]+" × "+dim[1]);
                    markHistory();updateHistoryVisibility();renderCurrent();updateLookIcons();dataChanged();
                });
            }catch(Exception|OutOfMemoryError problem){
                post(()->{if(ticket==loadSeq){waiting=false;busy=false;toast("照片已过期或无法解码");refreshState();}});
            }
        });
    }
    void fillLookBar(){
        lookItems.clear();lookImages.clear();lookRow.removeAllViews();
        for(Look l:library.strip()){
            LinearLayout item=add(lookRow,group(true),66,78,0);
            FrameLayout frame=add(item,new FrameLayout(this),66,54,0);pad(frame,3,3);
            ImageView icon=icon();frame.addView(icon,new FrameLayout.LayoutParams(MATCH,MATCH));
            icon.setImageBitmap(swatches.containsKey(l.id)?swatches.get(l.id):sample(l));
            lookImages.put(l.id,icon);lookItems.put(l.id,item);
            TextView title=add(item,label(l.name,11,TEXT,false),MATCH,23,0);
            title.setGravity(Gravity.CENTER);ellipsis(title);
            action(item,"选用 "+l.name,()->choose(l));
            item.setOnLongClickListener(v->{openLibrary(false);return true;});
            gap(lookRow,6);
        }
        overlay.layoutLooks();markLooks();updateLookIcons();
    }
    Bitmap sample(Look l){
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
    void updateLookIcons(){
        final int ticket=++thumbSeq;
        if(original==null)return;
        Bitmap b=original;
        List<Look> list=manager!=null&&!manager.photos?new ArrayList<>(looks):library.strip();
        list.removeIf(l->swatches.containsKey(l.id));
        if(list.isEmpty())return;
        thumbs.execute(()->{
            if(ticket!=thumbSeq||closed)return;
            int d=Math.min(b.getWidth(),b.getHeight());
            int tw=280,th=216;
            Bitmap tiny=Bitmap.createBitmap(tw,th,Bitmap.Config.ARGB_8888);
            int h=Math.max(1,d*th/tw),x=(b.getWidth()-d)/2,y=(b.getHeight()-h)/2;
            new Canvas(tiny).drawBitmap(b,new Rect(x,y,x+d,y+h),new Rect(0,0,tw,th),new Paint(Paint.FILTER_BITMAP_FLAG));
            for(Look l:list){
                if(ticket!=thumbSeq||closed)return;
                Bitmap icon=PhotoStore.render(tiny,l,()->false);
                post(()->{
                    if(ticket!=thumbSeq)return;
                    swatches.put(l.id,icon);
                    ImageView target=lookImages.get(l.id);
                    if(target!=null)target.setImageBitmap(icon);
                    if(manager!=null)manager.swatch(l.id,icon);
                });
            }
        });
    }
    void markLooks(){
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
        boolean enabled=chosen!=Look.ORIGINAL;
        slider.setEnabled(enabled);slider.setAlpha(enabled?1f:.32f);
        strengthValue.setAlpha(enabled?1f:.4f);
        editName.setText(enabled?"LUT   /   "+chosen.name:"原图");
    }
    void choose(Look l){
        library.selected(l,current);
        chosen=l;restoreId=l.id;
        prefs.edit().putString("look",chosen.id).apply();
        markLooks();renderCurrent();
    }
    @Override public void moveLook(int by){
        List<Look> strip=library.strip();
        int cur=Math.max(0,strip.indexOf(chosen));
        choose(strip.get((cur+by+strip.size())%strip.size()));
    }
    void renderCurrent(){
        final int ticket=++renderSeq;
        if(original==null||waiting)return;
        Bitmap src=original;
        Look look=chosen;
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
        if(code==PICK_LUT&&data.getClipData()!=null){
            ClipData batch=data.getClipData();
            for(int i=0;i<Math.min(batch.getItemCount(),MAX_IMPORTS);i++){
                Uri part=batch.getItemAt(i).getUri();
                if(part!=null&&"content".equals(part.getScheme()))io.execute(()->importLook(part,true));
            }
            if(batch.getItemCount()>MAX_IMPORTS)toast("一次最多导入 "+MAX_IMPORTS+" 个 LUT");
            return;
        }
        if(data.getData()==null)return;
        Uri uri=data.getData();
        if(!"content".equals(uri.getScheme())){toast("请从系统文件中选择");return;}
        if(code==PICK_LUT)io.execute(()->importLook(uri,false));
        else if(code==PICK_PHOTO)io.execute(()->importPhoto(uri));
    }
    void importPhoto(Uri uri){
        File temp=null;
        try{
            String name=displayName(uri,"Local.jpg");
            temp=File.createTempFile("local-",".part",dir);
            PhotoStore.copy(getContentResolver().openInputStream(uri),temp,PhotoFtp.LIMIT);
            File file=PhotoStore.publish(temp,name);
            LibraryData.received(this,file,"本机导入");
            post(()->{
                main.removeCallbacks(scheduledPreview);pending=null;
                automatic=!ReceiverService.active;
                fillHistory();showFile(file);
            });
        }catch(Exception problem){post(()->toast("导入失败，请选用 64 MB 内的照片"));}
        finally{if(temp!=null&&temp.exists())temp.delete();}
    }
    static String baseName(String name){return name.substring(0,name.length()-5);}
    void loadLooks(){
        File[] files=luts.listFiles((dir,name)->name.endsWith(".cube"));
        if(files==null||files.length==0)return;
        Arrays.sort(files);
        List<Look> extra=new ArrayList<>();
        for(File f:files){
            if(closed||extra.size()>=MAX_IMPORTS)break;
            try{extra.add(Look.read(f.getName(),baseName(f.getName()),new FileInputStream(f)));}
            catch(IOException ignored){}
        }
        post(()->{
            looks.addAll(extra);
            for(Look look:extra)if(look.id.equals(restoreId)){chosen=look;renderCurrent();}
            fillLookBar();dataChanged();
        });
    }
    void importLook(Uri uri,boolean batch){
        File temp=null;
        try{
            String name=displayName(uri,"Custom.cube");
            if(!name.toLowerCase(Locale.ROOT).endsWith(".cube"))throw new IOException("请选用 .cube 文件");
            String base=baseName(name).replaceAll("[^\\p{L}\\p{Nd}_ .-]","_").trim();
            if(base.isEmpty())base="Custom";
            base=base.substring(0,Math.min(50,base.length()));
            File[] files=luts.listFiles((f,s)->s.endsWith(".cube"));
            if(files!=null&&files.length>=MAX_IMPORTS)throw new IOException("最多保留 "+MAX_IMPORTS+" 个自定义 LUT，请在 LUT 库内移除旧 LUT");
            String id=base+".cube";
            for(int i=2;new File(luts,id).exists();i++)id=base+" "+i+".cube";
            temp=File.createTempFile("look-",".part",luts);
            PhotoStore.copy(getContentResolver().openInputStream(uri),temp,24L*1024*1024);
            Look l=Look.read(id,baseName(id),new FileInputStream(temp));
            if(!temp.renameTo(new File(luts,id)))throw new IOException("保存 LUT 失败");
            post(()->{
                looks.add(l);
                if(!batch&&manager==null)choose(l);
                if(batch&&manager==null)openLibrary(false);
                dataChanged();
                if(!batch)toast("已导入 LUT 库 · "+l.name);
            });
        }catch(Exception bad){
            String msg=bad instanceof IOException&&bad.getMessage()!=null?bad.getMessage():"读取 LUT 失败";
            post(()->toast(msg));
        }finally{if(temp!=null&&temp.exists())temp.delete();}
    }
    void export(){
        if(waiting||busy||original==null||rendered==null||picking)return;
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
