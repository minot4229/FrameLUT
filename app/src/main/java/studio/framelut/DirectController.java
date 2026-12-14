package studio.framelut;

import android.app.*;
import android.content.*;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import static studio.framelut.Panel.*;

/** Foreground-only client. The FTP service has its own settings and lifecycle. */
final class DirectController {
    final MainActivity a;
    private Panel.Sheet sheet;
    private AlertDialog verification;
    private TextView report, gateway, button;
    private EditText username, password;
    private CheckBox eye, latest, card2, remember;
    private LinearLayout form,credentials,profile;
    private TextView switchLogin;
    private boolean manual,forgetting;
    private final SavedCamera saved;
    private volatile Session current;
    private boolean ready;
    int count;
    String state="尚未连接";
    DirectController(MainActivity activity){a=activity;saved=new SavedCamera(a.prefs);}
    boolean active(){return current!=null;}
    boolean ready(){return ready&&active();}
    void open(){
        if(sheet!=null)return;
        sheet=a.new Sheet("相机直连");
        final Panel.Sheet d=sheet;
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        report=a.add(d.body,a.label("",14,MUTED,true),MATCH,WRAP,0);
        a.pad(report,0,6);
        gateway=a.add(d.body,a.label("",13,MUTED,false),MATCH,WRAP,0);
        a.pad(gateway,0,4);
        form=a.add(d.body,a.group(true),MATCH,WRAP,0);
        form.setPadding(0,a.dp(10),0,a.dp(6));
        TextView caution=a.add(form,a.label("机身「遥控拍摄设置 → 静态影像保存目的地」请选择「仅拍摄装置」，避免相机一直等待传输。",13,ACCENT,true),MATCH,WRAP,0);
        a.pad(caution,0,5);
        manual=false;
        profile=a.add(form,a.group(true),MATCH,WRAP,0);
        TextView title=a.add(profile,a.label("已记住一台相机，连接时自动核对指纹",13,OK,false),MATCH,WRAP,0);
        a.pad(title,0,6);
        LinearLayout row=a.add(profile,a.group(false),MATCH,43,0);
        switchLogin=a.add(row,a.pill("换账号",TEXT,SOFT,()->{
            if(!forgetting){manual=!manual;wipe();refresh();}
        }),0,36,1);
        a.gap(row,8);
        a.add(row,a.pill("忘记相机",ACCENT,SOFT,this::forget),0,36,1);
        credentials=a.add(form,a.group(true),MATCH,WRAP,0);
        TextView tips=a.add(credentials,a.label("手机先连相机的 DIRECT Wi-Fi。机身打开「网络 → 网络选项 → 访问身份验证信息」，在下方填机身显示的账号。",13,TEXT,false),MATCH,WRAP,0);
        tips.setLineSpacing(a.dp(3),1);
        a.gap(credentials,10);
        username=field("机身访问用户名",false);
        a.gap(credentials,8);
        password=field("机身访问密码",true);
        eye=option(credentials,"显示密码",false);
        eye.setOnCheckedChangeListener((v,on)->{
            int pos=password.getSelectionStart();
            password.setTransformationMethod(on?null:PasswordTransformationMethod.getInstance());
            password.setSelection(Math.max(0,Math.min(pos,password.length())));
        });
        remember=option(credentials,"记住这台相机（本机加密保存）",true);
        latest=option(form,"连拍只取最新 JPEG",a.prefs.getBoolean("direct_latest",true));
        card2=option(form,"读取卡槽 2（默认卡槽 1）",a.prefs.getInt("direct_slot",1)==2);
        button=a.add(d.body,a.pill("连接并核对指纹",BG,ACCENT,()->{
            if(active())disconnect("已断开");else start();
        }),MATCH,46,0);
        a.gap(d.body,8);
        d.note("机身访问密码与 Wi-Fi、FTP 密码各自独立。选择记住后，登录成功会替换上次保存的账号。请只在自己的手机上使用。");
        d.note("试用功能 · 在「连接/遥控拍摄 → 遥控拍摄功能」开启遥控拍摄，选「Wi-Fi Direct 信息」。拍摄格式用 JPEG 或 RAW & JPEG，静态影像保存目的地选「仅拍摄装置」。");
        d.note("等卡槽就绪后再拍。只取本次连接后新增的 JPEG，按拍摄间隔判断连拍，保留卡上的原片。请保持应用在前台。");
        d.dismissAction=()->{
            if(sheet==d){wipe();sheet=null;report=null;gateway=null;username=null;password=null;eye=null;latest=null;card2=null;button=null;form=null;credentials=null;profile=null;switchLogin=null;remember=null;}
        };
        d.show();refresh();
    }
    private EditText field(String hint,boolean hidden){
        EditText field=a.add(credentials,new EditText(a),MATCH,49,0);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setSaveEnabled(false);
        field.setHint(hint);
        field.setHintTextColor(MUTED);field.setTextSize(16);field.setTextColor(TEXT);
        field.setInputType(InputType.TYPE_CLASS_TEXT|(hidden?InputType.TYPE_TEXT_VARIATION_PASSWORD:
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD));
        field.setSingleLine(true);
        field.setBackground(a.box(BG,10,0));a.pad(field,14,0);
        return field;
    }
    private CheckBox option(LinearLayout parent,String title,boolean on){
        CheckBox b=a.add(parent,new CheckBox(a),MATCH,39,0);
        b.setTextColor(TEXT);b.setTextSize(13);b.setText(title);b.setChecked(on);return b;
    }
    private void wipe(){
        if(password!=null){password.getText().clear();eye.setChecked(false);}
        if(username!=null)username.getText().clear();
    }
    private void forget(){
        if(forgetting||active())return;
        new AlertDialog.Builder(a).setTitle("忘记这台相机？")
            .setMessage("将删除本机保存的直连账号、密码和指纹。FTP 设置和照片会保留。")
            .setNegativeButton("取消",null)
            .setPositiveButton("忘记",(d,w)->{
                if(active()||forgetting)return;
                forgetting=true;wipe();state="正在删除账号";refresh();
                a.io.execute(()->{
                    boolean success=saved.forget();
                    a.post(()->{forgetting=false;manual=false;state=success?"已忘记相机":"未能完整清除账号，请重试";refresh();});
                });
            }).show();
    }
    private boolean useSaved(){return saved.exists()&&!manual;}
    void refresh(){
        if(sheet==null)return;
        report.setText(state+(active()?"   ·   已收 "+count+" 张":""));
        report.setTextColor(ready()?OK:active()?TEXT:ACCENT);
        CameraLink.Route net=active()?current.net:CameraLink.route(a);
        gateway.setText(net==null?"未找到 Wi-Fi 网关，请先连接相机 Wi-Fi":"当前 Wi-Fi 网关    "+net.host());
        form.setVisibility(active()?View.GONE:View.VISIBLE);
        profile.setVisibility(saved.exists()?View.VISIBLE:View.GONE);
        credentials.setVisibility(useSaved()?View.GONE:View.VISIBLE);
        switchLogin.setText(manual?"用已存账号":"换账号");
        remember.setText(saved.exists()?"登录成功后替换已存账号":"记住这台相机（本机加密保存）");
        button.setEnabled(!forgetting&&(!active()||!current.cancelling));
        button.setText(active()?(current.cancelling?"正在断开":"断开直连"):useSaved()?"连接已记住的相机":"连接并核对指纹");
        button.setContentDescription(button.getText());
    }
    private void start(){
        if(a.monitor.remote()){a.toast("USB 正在取景并收图，请先停止 USB 监看");return;}
        if(forgetting||active())return;
        CameraLink.Route route=CameraLink.route(a);
        if(route==null){state="请先加入相机的 Wi-Fi，选择保持连接";refresh();return;}
        boolean reuse=useSaved(),saveNew=!reuse&&remember.isChecked();
        if(!reuse&&username.length()==0){username.setError("请填写机身访问用户名");return;}
        if(!reuse&&password.length()==0){password.setError("请填写机身访问密码");return;}
        String user=reuse?null:username.getText().toString();
        byte[] pass=reuse?new byte[0]:password.getText().toString().getBytes(StandardCharsets.UTF_8);
        int slot=card2.isChecked()?2:1;
        boolean lastOnly=latest.isChecked();
        a.prefs.edit().putInt("direct_slot",slot).putBoolean("direct_latest",lastOnly).apply();
        wipe();
        Session task=new Session(route);
        current=task;count=0;ready=false;state="正在连接相机";
        refresh();a.refreshState();
        task.worker=new Thread(()->task.run(user,pass,saveNew,slot,lastOnly),"FrameLUT-Direct");
        task.worker.start();
    }
    private void dismissVerification(){
        AlertDialog dialog=verification;verification=null;
        if(dialog!=null)dialog.dismiss();
    }
    void disconnect(String reason){
        Session prior=current;
        if(prior==null||prior.cancelling)return;
        prior.cancelReason=reason;prior.cancelling=true;
        ready=false;state="正在断开直连";
        dismissVerification();
        prior.gate.countDown();
        prior.worker.interrupt();
        new Thread(prior.link::close,"FrameLUT-Disconnect").start();
        refresh();if(!a.closed)a.refreshState();
    }
    void close(){
        disconnect("已断开");
        if(sheet!=null)sheet.dismiss();
    }
    private byte[] guid(){
        String saved=a.prefs.getString("direct_id","");
        if(saved.length()>0){
            byte[] bytes=android.util.Base64.decode(saved,android.util.Base64.NO_WRAP);
            if(bytes.length==16)return bytes;
        }
        byte[] bytes=new byte[16];new SecureRandom().nextBytes(bytes);
        a.prefs.edit().putString("direct_id",android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP)).apply();
        return bytes;
    }

    private final class Session implements SonyPhotos.Sink {
        final CameraLink.Route net;
        final CameraLink link;
        final CountDownLatch gate=new CountDownLatch(1);
        volatile boolean accepted,cancelling;
        String cancelReason,verifiedId;
        boolean changedKey;
        Thread worker;
        Session(CameraLink.Route route){net=route;link=new CameraLink(route);}
        @Override public boolean stopped(){return cancelling||a.closed||current!=this;}
        boolean checkKey(String fingerprint){
            if(stopped())return false;
            a.post(()->{
                if(stopped())return;
                state="请在机身核对指纹";refresh();
                AlertDialog prompt=new AlertDialog.Builder(a)
                        .setTitle("核对相机指纹")
                        .setMessage("与相机「访问身份验证信息」的指纹逐字核对。只有完全相同时才能继续。\n\n"+fingerprint)
                        .setPositiveButton("指纹一致，连接",(d,w)->{accepted=true;gate.countDown();})
                        .setNegativeButton("取消",(d,w)->gate.countDown()).create();
                prompt.setOnDismissListener(d->gate.countDown());
                prompt.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                verification=prompt;prompt.show();
                TextView message=prompt.findViewById(android.R.id.message);
                if(message!=null){message.setTypeface(android.graphics.Typeface.MONOSPACE);message.setTextSize(15);}
            });
            try{
                if(!gate.await(65,TimeUnit.SECONDS)||!accepted||stopped())return false;
                verifiedId=fingerprint;return true;
            }
            catch(InterruptedException e){Thread.currentThread().interrupt();return false;}
        }
        public void status(String text){
            a.post(()->{
                if(stopped())return;
                state=text;
                if(text.contains("就绪")||text.contains("等待拍摄")||text.contains("正在接收"))ready=true;
                refresh();a.refreshState();
            });
        }
        @Override public void received(String name,byte[] jpeg)throws IOException{
            if(stopped())return;
            if(jpeg.length<4||jpeg.length>PhotoFtp.LIMIT||(jpeg[0]&255)!=255||(jpeg[1]&255)!=216)
                throw new IOException("影像不是有效 JPEG");
            if(a.dir.getUsableSpace()<PhotoFtp.LIMIT*2)throw new IOException("可用空间不足");
            File part=File.createTempFile("direct-",".part",a.dir);
            try{
                try(OutputStream out=new FileOutputStream(part)){out.write(jpeg);}
                if(stopped())return;
                File file=PhotoStore.publish(part,name);
                a.post(()->{
                    if(stopped())return;
                    count++;
                    refresh();
                    if(sheet!=null)sheet.dismiss();
                    a.onDirectPhoto(file);
                });
            }finally{if(part.exists())part.delete();}
        }
        void authenticate(String user,byte[] pass,boolean saveNew)throws IOException{
            if(user==null){
                try(CameraAccount profile=saved.load()){
                    if(stopped())return;
                    link.login(profile.user,profile.password,id->{
                        changedKey=!profile.matches(id);
                        return !changedKey&&!stopped();
                    });
                }
                return;
            }
            try{
                link.login(user,saveNew?pass.clone():pass,this::checkKey);
                if(!saveNew||stopped()||verifiedId==null)return;
                try(CameraAccount account=new CameraAccount(user,pass,verifiedId)){
                    saved.save(account);
                    a.post(()->{manual=false;if(!stopped())a.toast("已记住这台相机");});
                }catch(IOException e){
                    a.post(()->{if(!stopped())a.toast("已登录，但未能保存新账号");});
                }
            }finally{Arrays.fill(pass,(byte)0);}
        }
        void run(String user,byte[] pass,boolean saveNew,int slot,boolean lastOnly){
            String finish="已断开";
            try(CameraLink cleanup=link){
                authenticate(user,pass,saveNew);
                if(stopped())return;
                status("已通过认证，正在建立传图会话");
                try(PtpWire wire=link.connectPtp(guid())){
                    if(!stopped())new SonyPhotos(wire,this).watch(slot,lastOnly);
                }
            }catch(InterruptedException e){
                Thread.currentThread().interrupt();
            }catch(IOException e){
                String msg=e.getMessage();
                finish=msg!=null&&msg.length()<190&&msg.matches(".*[\\u4e00-\\u9fff].*")?msg:"相机连接中断，请检查机身状态和 Wi-Fi 后重连";
            }catch(LinkageError e){
                finish="当前系统的加密组件不兼容";
            }catch(RuntimeException e){
                finish="连接未完成，请检查机身设置后重试";
            }finally{
                Arrays.fill(pass,(byte)0);
                final String result=changedKey?"相机指纹与记录不一致，未发送密码。请核对相机和 Wi-Fi。":
                        link.timedOut()?"相机响应超时，请返回取景画面后重连":finish;
                a.post(()->{
                    if(current!=this)return;
                    current=null;ready=false;state=cancelling?cancelReason:result;dismissVerification();refresh();a.refreshState();
                    if(sheet==null&&!cancelling)a.toast(result);
                });
            }
        }
    }
}
