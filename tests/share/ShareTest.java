package studio.framelut;

import android.app.*;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.database.Cursor;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.view.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Runs under a disposable app ID. Intercept all choosers before they reach another app. */
public final class ShareTest extends Instrumentation {
    private MainActivity a;
    private boolean snapshots;
    private final BlockingQueue<Intent> outgoing=new LinkedBlockingQueue<>();
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static void checkScreenOn(Window window){
        check((window.getAttributes().flags&WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)!=0,
                "visible FrameLUT window should keep the screen on");
    }
    private void ui(Runnable r)throws Exception{
        FutureTask<Void> task=new FutureTask<>(r,null);
        runOnMainSync(task);task.get();
    }
    private void await(BooleanSupplier ready,String msg)throws Exception{
        long end=SystemClock.uptimeMillis()+15000;
        while(SystemClock.uptimeMillis()<end){
            FutureTask<Boolean> check=new FutureTask<>(ready::getAsBoolean);
            runOnMainSync(check);
            if(check.get())return;
            SystemClock.sleep(60);
        }
        throw new AssertionError(msg);
    }
    private void ready(File file)throws Exception{
        await(()->file.equals(a.current)&&!a.waiting&&!a.busy&&a.requestedLook==null&&a.rendered!=null,"load photo");
    }
    private static View find(View v,String desc){
        if(desc.equals(v.getContentDescription()))return v;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++){
                View child=find(group.getChildAt(i),desc);
                if(child!=null)return child;
            }
        }
        return null;
    }
    private View control(String desc){
        Dialog dialog=a.bubbles!=null?a.bubbles:a.manager;
        return find(dialog==null?a.viewBox:dialog.getWindow().getDecorView(),desc);
    }
    private void tap(String desc)throws Exception{
        ui(()->{
            View v=control(desc);
            check(v!=null&&v.isEnabled()&&v.isShown()&&v.performClick(),"missing button "+desc);
        });
    }
    private void bubbleReady()throws Exception{
        await(()->{
            if(a.bubbles==null||a.bubbles.active==null||a.bubbles.recommended.size()!=3||!a.bubbles.field.isLaidOut())return false;
            View apply=control("应用调色");
            return apply!=null&&apply.isEnabled()&&apply.isShown();
        },"bubble recommendations and preview");
    }
    private void rotateBubbles(boolean landscape)throws Exception{
        ui(()->a.setRequestedOrientation(landscape?ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE:ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));
        await(()->{
            if(a.bubbles==null)return false;
            View root=a.bubbles.getWindow().getDecorView();
            if(root.getWidth()<=0||root.getHeight()<=0||(root.getWidth()>root.getHeight())!=landscape)return false;
            for(View v:new View[]{a.bubbles.field,control("场景推荐"),control("随机 LUT"),control("应用调色")}){
                Rect r=new Rect();
                if(v==null||!v.getGlobalVisibleRect(r)||r.width()!=v.getWidth()||r.height()!=v.getHeight())return false;
            }
            return true;
        },"clipped bubble controls in "+(landscape?"landscape":"portrait"));
    }
    private void snapshot(String tag)throws Exception{
        if(!snapshots)return;
        SystemClock.sleep(400);
        a.thumbs.submit(()->{}).get(20,TimeUnit.SECONDS);
        waitForIdleSync();
        Bitmap[] result=new Bitmap[1];
        ui(()->{
            View root=a.bubbles.getWindow().getDecorView();
            float scale=Math.min(1f,1152f/Math.max(root.getWidth(),root.getHeight()));
            Bitmap image=Bitmap.createBitmap(Math.round(root.getWidth()*scale),Math.round(root.getHeight()*scale),Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(image);
            canvas.scale(scale,scale);root.draw(canvas);result[0]=image;
        });
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        result[0].compress(Bitmap.CompressFormat.JPEG,92,out);result[0].recycle();
        Bundle status=new Bundle();
        status.putString("stream","frame-"+tag+"="+android.util.Base64.encodeToString(out.toByteArray(),android.util.Base64.NO_WRAP)+"\n");
        sendStatus(0,status);
    }
    private boolean panelVisible(String desc){
        View button=control(desc);
        if(button==null||!button.isShown()||!button.getGlobalVisibleRect(new Rect()))return false;
        for(View v=button;v!=null;v=v.getParent() instanceof View?(View)v.getParent():null)
            if(v.getAlpha()==0f)return false;
        return true;
    }
    private void previewHandles()throws Exception{
        String grip="工具栏手柄";
        String[] handles={"操作栏手柄","照片栏手柄",grip,"LUT 栏手柄"};
        String[] others={"更多","照片库","LUT 库"};
        await(()->panelVisible(grip)&&panelVisible("气泡试色"),"preview handles ready");
        ui(()->{
            for(String desc:handles)
                check(panelVisible(desc)&&control(desc).isClickable()&&!control(desc).isSelected(),"initial handle "+desc);
            for(String desc:others)check(panelVisible(desc),"missing panel "+desc);
        });
        try{
            tap(grip);
            ui(()->{
                check(control(grip).isSelected(),"pin toolbar");
                a.overlay.setVisible(false,false);
                View bubbles=control("气泡试色");
                check(panelVisible("气泡试色")&&bubbles.isEnabled()&&bubbles.isClickable(),"pinned toolbar hidden");
                for(String desc:others)check(!panelVisible(desc),"unpinned panel shown "+desc);
                a.overlay.setVisible(true,false);
            });
            tap(grip);
            ui(()->{
                check(!control(grip).isSelected(),"unpin toolbar");
                a.overlay.setVisible(false,false);
                check(!panelVisible("气泡试色"),"unpin ignored");
                a.overlay.setVisible(true,false);
            });
            int[] start=new int[2];
            ui(()->{
                View handle=control(grip);
                control("气泡试色").getLocationInWindow(start);
                int[] origin=new int[2];
                handle.getLocationOnScreen(origin);
                float x=origin[0]+handle.getWidth()/2f,y=origin[1]+handle.getHeight()/2f;
                float dx=a.landscape()?0:-a.dp(48),dy=a.landscape()?a.dp(48):0;
                long t=SystemClock.uptimeMillis();
                int[] actions={MotionEvent.ACTION_DOWN,MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP};
                for(int i=0;i<actions.length;i++){
                    MotionEvent event=MotionEvent.obtain(t,t+i*30,actions[i],x+(i==0?0:dx),y+(i==0?0:dy),0);
                    // Raw pointer coordinates stay fixed from MOVE to UP even as the grip moves.
                    handle.getLocationOnScreen(origin);
                    event.offsetLocation(-origin[0],-origin[1]);
                    try{check(handle.dispatchTouchEvent(event),"toolbar drag ignored");}
                    finally{event.recycle();}
                }
            });
            int[] position=new int[2];
            await(()->{
                control("气泡试色").getLocationInWindow(position);
                return !Arrays.equals(start,position);
            },"toolbar did not move");
            ui(()->check(!control(grip).isSelected(),"drag also toggled pin"));
            ui(()->a.overlay.resetPanels());
            await(()->{
                control("气泡试色").getLocationInWindow(position);
                return Arrays.equals(start,position)&&!control(grip).isSelected();
            },"reset toolbar position");
        }finally{
            ui(()->a.overlay.setVisible(true,false));
        }
    }
    private void previewBubbles(File file)throws Exception{
        tap("气泡试色");bubbleReady();
        ui(()->{
            checkScreenOn(a.bubbles.getWindow());
            Set<String> ids=new HashSet<>();
            for(Look look:a.bubbles.recommended)
                check(look!=Look.ORIGINAL&&a.looks.get(look.id)==look&&ids.add(look.id),"invalid recommendation");
            check(control("场景推荐").isSelected(),"scene mode default");
        });
        tap("场景推荐");
        ui(()->check(!control("场景推荐").isSelected(),"scene mode off"));
        tap("场景推荐");
        ui(()->check(control("场景推荐").isSelected(),"scene mode on"));
        int orientation=a.getRequestedOrientation();
        try{
            rotateBubbles(true);
            bubbleReady();snapshot("wide");
            ui(()->{
                Look second=a.bubbles.recommended.get(1);
                View button=control("推荐 2 "+second.name);
                check(button!=null&&button.performClick()&&a.bubbles.active==second,"tap second bubble");
            });
            bubbleReady();
            ui(()->{
                View field=a.bubbles.field;
                long t=SystemClock.uptimeMillis();
                int[] actions={MotionEvent.ACTION_DOWN,MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP};
                for(int i=0;i<actions.length;i++){
                    MotionEvent event=MotionEvent.obtain(t,t+i*20,actions[i],field.getWidth()*(.5f-.1f*i),field.getHeight()*.5f,0);
                    try{
                        boolean accepted=field.dispatchTouchEvent(event);
                        if(i==0)check(accepted,"bubble drag ignored");
                    }
                    finally{event.recycle();}
                }
            });
            rotateBubbles(false);
            ui(()->a.bubbles.field.center(a.bubbles.active,false));
            snapshot("tall");
            Set<Look> draws=new HashSet<>();
            for(int i=0;i<3;i++){
                tap("随机 LUT");bubbleReady();
                ui(()->{
                    check(a.bubbles.active!=Look.ORIGINAL&&draws.add(a.bubbles.active),"repeated shuffle");
                    LibraryData.Grade grade=a.library.grade(file);
                    check(grade.look==a.chosen&&"Red.cube".equals(a.chosen.id)&&a.amount==42&&grade.amount==42,"preview changed grade");
                });
            }
            tap("返回");
            await(()->a.bubbles==null,"cancel bubbles");
            ui(()->check(a.library.grade(file).amount==42&&a.amount==42&&"Red.cube".equals(a.chosen.id),"cancel changed grade"));
        }finally{ui(()->a.setRequestedOrientation(orientation));}
    }
    private void applyBubbles(File file,File other)throws Exception{
        ui(()->a.openBubbles(true));bubbleReady();
        Look[] chosen=new Look[1];
        ui(()->{
            chosen[0]=a.bubbles.active;
            check(chosen[0]!=Look.ORIGINAL&&a.chosen==Look.ORIGINAL,"random entry applied early");
        });
        tap("应用调色");
        await(()->a.bubbles==null,"apply bubbles");ready(file);
        ui(()->{
            check(a.chosen==chosen[0]&&a.library.grade(file).look==chosen[0],"bubble grade not applied");
            a.review(other);
        });
        ready(other);
        ui(()->{check(a.chosen==Look.ORIGINAL,"bubble grade leaked");a.review(file);});
        ready(file);
        ui(()->check(a.chosen==chosen[0]&&a.amount==a.library.grade(file).amount,"bubble grade not restored"));
    }
    private File photo(String name)throws Exception{
        File dir=PhotoStore.folder(getTargetContext());
        File tmp=File.createTempFile("share",".part",dir);
        Bitmap src=Bitmap.createBitmap(640,480,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(src);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new LinearGradient(0,0,0,430,0xff6a95b5,0xffffd59a,Shader.TileMode.CLAMP));
        canvas.drawPaint(paint);paint.setShader(null);
        paint.setColor(0xffffefb7);canvas.drawCircle(380,190,72,paint);
        for(int i=0;i<4;i++){
            paint.setColor(new int[]{0xff9b8c79,0xff59736b,0xff344957,0xff10252a}[i]);
            Path hill=new Path();hill.moveTo(0,480);
            for(int x=0;x<=640;x+=4)hill.lineTo(x,(float)(230+60*i+Math.sin(x*.012+i*2)*51+Math.sin(x*.039-i)*6));
            hill.lineTo(640,480);hill.close();canvas.drawPath(hill,paint);
        }
        // Black reference patch for the JPEG LUT strength assertions.
        paint.setColor(Color.BLACK);canvas.drawRect(0,0,64,64,paint);
        try(OutputStream out=new FileOutputStream(tmp)){
            check(src.compress(Bitmap.CompressFormat.JPEG,95,out),"synthetic JPEG");
        }finally{src.recycle();}
        return PhotoStore.publish(tmp,name);
    }
    private void launch()throws Exception{
        a=(MainActivity)startActivitySync(new Intent(getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        await(()->!a.loadingCatalogue,"catalogue finished");
    }
    private Uri[] verify(int...red)throws Exception{
        Intent chooser=outgoing.poll(12,TimeUnit.SECONDS);
        check(chooser!=null&&chooser.getClipData().getItemCount()==red.length,"chooser grant count");
        Intent send=chooser.getParcelableExtra(Intent.EXTRA_INTENT);
        boolean single=red.length==1;
        check((single?Intent.ACTION_SEND:Intent.ACTION_SEND_MULTIPLE).equals(send.getAction()),"send action");
        check("image/jpeg".equals(send.getType())&&send.getPackage()==null,"type and target");
        for(Intent intent:new Intent[]{chooser,send}){
            check((intent.getFlags()&Intent.FLAG_GRANT_READ_URI_PERMISSION)!=0,"read grant");
            check((intent.getFlags()&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==0,"no write grant");
        }
        List<Uri> streams=single?Collections.singletonList(send.getParcelableExtra(Intent.EXTRA_STREAM))
                :send.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
        check(streams.size()==red.length&&new HashSet<>(streams).size()==red.length,"unique streams");
        ContentResolver resolver=a.getContentResolver();
        for(int i=0;i<red.length;i++){
            Uri uri=streams.get(i);
            check(uri.equals(send.getClipData().getItemAt(i).getUri())&&uri.equals(chooser.getClipData().getItemAt(i).getUri()),"clip order");
            check("content".equals(uri.getScheme())&&"image/jpeg".equals(resolver.getType(uri)),"scoped JPEG");
            try(Cursor c=resolver.query(uri,null,null,null,null)){
                check(c.moveToFirst()&&c.getLong(c.getColumnIndexOrThrow(OpenableColumns.SIZE))>0,"size");
                check(c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)).endsWith(".jpg"),"display name");
            }
            try(InputStream stream=resolver.openInputStream(uri)){
                Bitmap image=BitmapFactory.decodeStream(stream);
                int pixel=image.getPixel(32,32);
                check(Math.abs(Color.red(pixel)-red[i])<=3&&Color.green(pixel)<4&&Color.blue(pixel)<4,"wrong grade at "+i+" red="+Color.red(pixel));
                image.recycle();
            }
            try(ParcelFileDescriptor fd=resolver.openFileDescriptor(uri,"rw")){throw new AssertionError("writable");}
            catch(FileNotFoundException|SecurityException expected){}
        }
        return streams.toArray(new Uri[0]);
    }
    private void exercise()throws Exception{
        Context c=getTargetContext();
        check("studio.framelut.sharetest".equals(c.getPackageName()),"isolated package");
        // Reused test APKs need clean synthetic fixtures for the migration assertions.
        for(File old:PhotoStore.history(PhotoStore.folder(c)))Files.deleteIfExists(old.toPath());
        for(PickStore.Pick old:new PickStore(c.getFilesDir()).list())check(old.remove(),"old synthetic pick");
        File[] temporary=new File(c.getCacheDir(),"share").listFiles();
        if(temporary!=null)for(File old:temporary)if(old.getName().endsWith(".jpg"))Files.deleteIfExists(old.toPath());
        File one=photo("DSC.jpg"),two=photo("DSC.jpg"),three=photo("Third.jpg");
        File dir=new File(c.getFilesDir(),"looks");dir.mkdirs();
        File cube=new File(dir,"Red.cube");
        try(PrintWriter out=new PrintWriter(cube,"UTF-8")){
            out.println("LUT_3D_SIZE 2");
            for(int i=0;i<8;i++)out.println("1 0 0");
        }
        c.getSharedPreferences("settings",0).edit().clear().putString("look","Red.cube").putInt("amount",42).commit();
        c.getSharedPreferences("catalog_v1",0).edit().clear().putString("p/"+one.getName()+"/lut","Red.cube").commit();
        launch();ready(three);
        ui(()->{a.refreshState();checkScreenOn(a.getWindow());});
        previewHandles();
        previewBubbles(three);
        ui(()->{
            check(a.library.grade(one).amount==42&&a.amount==42,"migration");
            check(a.library.grade(two).look==Look.ORIGINAL,"untouched legacy grade");
            a.review(one);
        });
        ready(one);
        ui(()->a.choose(a.looks.get("Red.cube"),20));
        ready(one);
        ui(()->a.review(two));
        ready(two);
        ui(()->a.choose(a.looks.get("Red.cube"),80));
        ready(two);
        ui(()->{
            check(a.library.grade(one).amount==20&&a.library.grade(two).amount==80,"same name independent");
            check(a.library.grade(three).amount==42,"other photo changed");
            a.review(two);a.review(one);
        });
        ready(one);
        ui(()->check(a.amount==20&&a.slider.getProgress()==20&&a.library.strength(a.chosen)==80,"restored slider"));
        tap("分享调色照片");
        verify(51);
        ui(()->a.openLibrary(true));
        ui(()->checkScreenOn(a.manager.getWindow()));
        tap("多选分享");
        tap("选择 Third.jpg");
        tap("选择 DSC.jpg");
        tap("切换到列表视图");
        tap("分享 2 张");
        verify(107,204);
        tap("全选");
        tap("分享 3 张");
        verify(107,204,51);
        tap("取消");
        ui(()->{a.manager.dismiss();a.finish();});
        waitForIdleSync();launch();ready(three);
        ui(()->{
            check(a.amount==42&&"Red.cube".equals(a.chosen.id),"restart and global default");
            PhotoShare.recent(a,Arrays.asList(one.getName(),two.getName(),three.getName()));
            a.choose(Look.ORIGINAL);
        });
        Uri[] uris=verify(51,204,107);
        File cache=new File(a.getCacheDir(),"share");
        File old=new File(cache,uris[0].getLastPathSegment());
        check(old.setLastModified(System.currentTimeMillis()-30*3600000L),"old timestamp");
        ShareProvider.purge(a);
        check(!old.exists()&&new File(cache,uris[1].getLastPathSegment()).exists(),"cache expiration");
        int before=cache.list().length;
        ui(()->PhotoShare.recent(a,Arrays.asList(one.getName(),"missing.jpg")));
        await(()->a.sharing==null,"failure handling");
        a.io.submit(()->{}).get(5,TimeUnit.SECONDS);
        check(outgoing.isEmpty()&&cache.list().length==before,"partial share escaped");
        ui(()->{PhotoShare.recent(a,Arrays.asList(one.getName(),two.getName()));a.sharing.cancel();});
        a.io.submit(()->{}).get(5,TimeUnit.SECONDS);
        check(outgoing.isEmpty()&&cache.list().length==before,"cancelled share escaped");
        PickStore picks=new PickStore(a.getFilesDir());
        Look red=a.looks.get("Red.cube");
        picks.keep(one,"kept",red,20);
        ui(()->{a.library.forget(red);a.removeLook(red);});
        Files.delete(cube.toPath());
        ui(()->{
            check(a.library.grade(one).look==Look.ORIGINAL&&a.library.grade(two).amount==0,"removed LUT");
            PhotoShare.saved(a,picks.list());
        });
        verify(51);
        applyBubbles(three,one);
        ui(()->a.finish());
    }
    @Override public void onCreate(Bundle extras){
        super.onCreate(extras);snapshots=extras!=null&&"yes".equals(extras.getString("snapshots"));start();
    }
    @Override public void onStart(){
        Bundle result=new Bundle();
        addMonitor(new ActivityMonitor(){
            @Override public ActivityResult onStartActivity(Intent intent){
                if(!Intent.ACTION_CHOOSER.equals(intent.getAction()))return null;
                outgoing.add(intent);return new ActivityResult(Activity.RESULT_CANCELED,null);
            }
        });
        try{
            exercise();
            result.putString("stream","PASS: photo grades, scene suggestions, bubble rotation, shuffle, cancel, apply, same names, restart, UI selection, sharing, JPEG colors, URI permissions, cancellation, expiry and saved versions");
            finish(Activity.RESULT_OK,result);
        }catch(Throwable e){
            result.putString("stream","FAIL: "+android.util.Log.getStackTraceString(e));
            finish(Activity.RESULT_CANCELED,result);
        }
    }
}
