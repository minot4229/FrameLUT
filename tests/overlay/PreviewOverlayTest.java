package studio.framelut;

import android.app.*;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.*;
import android.view.*;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** On-device test using synthetic readings. No camera or photographs required. */
public final class PreviewOverlayTest extends Instrumentation {
    private static final String BAR="M\n1/100\nF4\nISO AUTO\n+0.0 EV";
    private static final String SIDE="单拍\n风格 FL2\nAF-C\n广域\nWB 自动\n电量 70%\nLUT  80%\n模拟色彩";
    private MainActivity a;
    private Throwable failure;
    private TextView bar,side;
    private int left,right;
    private String hit="";
    private static void check(boolean ok,String message){
        if(!ok)throw new AssertionError(message);
    }
    private TextView find(String label){
        for(int i=0;i<a.viewBox.getChildCount();i++){
            View v=a.viewBox.getChildAt(i);
            if(v instanceof TextView&&label.contentEquals(((TextView)v).getText()))return (TextView)v;
        }
        throw new AssertionError("Missing independent readout");
    }
    private Rect bounds(View t){
        Rect r=new Rect();
        check(t.isShown()&&t.getAlpha()==1&&t.getGlobalVisibleRect(r),"View disappeared: "+t);
        check(r.width()==t.getWidth()&&r.height()==t.getHeight(),"View clipped: "+t);
        return r;
    }
    private void tap(View t){
        Rect r=bounds(t);
        int[] origin=new int[2];a.viewBox.getLocationInWindow(origin);
        int[] location=new int[2];t.getLocationInWindow(location);
        hit=" "+a.viewBox.getWidth()+"x"+a.viewBox.getHeight()+" target="+r+" window="+location[0]+","+location[1]+" root="+origin[0]+","+origin[1];
        long time=SystemClock.uptimeMillis();
        for(int action:new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}){
            MotionEvent m=MotionEvent.obtain(time,time,action,r.centerX()-origin[0],r.centerY()-origin[1],0);
            try{check(a.viewBox.dispatchTouchEvent(m),"Tap missed readout");}
            finally{m.recycle();}
            hit+=" pressed="+t.isPressed();
        }
    }
    private void step(Runnable action)throws Throwable{
        runOnMainSync(()->{try{action.run();}catch(Throwable e){failure=e;}});
        if(failure!=null)throw failure;
        SystemClock.sleep(210);waitForIdleSync();
    }
    private View toolbar(String name){
        try{
            Field f=PreviewOverlay.class.getDeclaredField(name);
            f.setAccessible(true);
            return (View)f.get(a.overlay);
        }catch(ReflectiveOperationException e){throw new AssertionError("Missing toolbar "+name,e);}
    }
    private Rect checkExtras(boolean landscape){
        LinearLayout extras=(LinearLayout)toolbar("extras");
        Rect screen=bounds(a.viewBox),area=bounds(extras);
        check(extras.getOrientation()==(landscape?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL),"Extras orientation");
        if(landscape){
            check(Math.abs(area.top-screen.top-a.dp(12))<=1&&Math.abs(area.centerX()-screen.centerX())<=1,
                    "Extras should be centered at top: "+area);
        }else{
            check(Math.abs(screen.right-area.right-a.dp(12))<=1&&area.top>=bounds(toolbar("actions")).bottom,
                    "Extras should be on right below actions: "+area);
        }
        for(String name:new String[]{"actions","rail","dock"}){
            Rect other=bounds(toolbar(name));
            check(!Rect.intersects(area,other),"Extras overlap "+name+": "+area+" and "+other);
        }
        Set<String> labels=new HashSet<>();
        for(int i=0;i<extras.getChildCount();i++){
            TextView button=(TextView)extras.getChildAt(i);
            check(area.contains(bounds(button))&&button.isClickable(),"Unreachable extra action "+button.getText());
            labels.add(button.getText().toString());
        }
        check(labels.containsAll(Arrays.asList("工具","试色","保留","辅助")),"Missing photo actions "+labels);
        return area;
    }
    private void exerciseExtras(boolean landscape)throws Throwable{
        Bitmap placeholder=Bitmap.createBitmap(2,2,Bitmap.Config.ARGB_8888);
        Rect initial=new Rect();
        try{
            step(()->{
                // Exercise the widest set of controls even on a fresh install, without importing anything.
                if(a.original==null)a.original=placeholder;
                a.overlay.updateActions(true);
                toolbar("rail").setVisibility(View.VISIBLE);
            });
            step(()->{
                initial.set(checkExtras(landscape));
                // Drive a half drag synchronously so the fade check also works with animations disabled.
                a.overlay.drag(a.dp(38)/2f);
                View layer=toolbar("layer"),extras=toolbar("extras");
                check(Math.abs(layer.getAlpha()-.5f)<.01f,"Toolbar fade did not reach half opacity");
                for(String name:new String[]{"actions","rail","dock","extras"}){
                    View panel=toolbar(name);
                    check(panel.getParent()==layer&&panel.isShown()&&panel.getAlpha()==1f,name+" does not share the fade");
                }
                check(landscape?extras.getTranslationY()<0&&extras.getTranslationX()==0:
                        extras.getTranslationX()>0&&extras.getTranslationY()==0,"Extras slide toward the wrong edge");
                a.overlay.setVisible(false,true);
            });
            step(()->{
                check(toolbar("layer").getAlpha()==0f,"Hidden overlay retained opacity");
                for(String name:new String[]{"actions","rail","dock","extras"})
                    check(!toolbar(name).isShown(),name+" remained visible when tools hid");
                a.overlay.setVisible(true,true);
            });
            step(()->{
                check(toolbar("layer").getAlpha()==1f,"Toolbar opacity did not recover");
                check(initial.equals(checkExtras(landscape)),"Extras moved after restoring the overlay");
            });
        }finally{
            runOnMainSync(()->{
                if(a.original==placeholder)a.original=null;
                a.refreshState();a.overlay.layoutHistory();a.overlay.setVisible(!a.immersed,false);
                placeholder.recycle();
            });
        }
    }
    private void exercise(boolean landscape)throws Throwable{
        step(()->a.setRequestedOrientation(landscape?ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE:ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));
        SystemClock.sleep(550);
        exerciseExtras(landscape);
        step(()->{
            check((a.viewBox.getWidth()>a.viewBox.getHeight())==landscape,"Unexpected orientation");
            a.overlay.readouts(BAR,SIDE);bar=find(BAR);side=find(SIDE);
        });
        step(()->{
            left=bounds(bar).left;right=bounds(side).right;
            check(left>=a.dp(landscape?94:12)&&a.viewBox.getWidth()-right>=a.dp(landscape?80:12),"Readout covers tools");
            check(Math.abs(bounds(bar).centerY()-bounds(side).centerY())<=1,"Vertical alignment");
            a.immersive();
        });
        step(()->{
            check(!landscape||bounds(bar).left<left,"Exposure did not move to edge");
            check(Math.abs(bounds(bar).left-a.dp(12))<=1,"Left edge");
            check(Math.abs(a.viewBox.getWidth()-bounds(side).right-a.dp(12))<=1,"Right edge");
            check(!landscape||bounds(side).right>right,"Status did not move to edge");
            check(!Rect.intersects(bounds(bar),bounds(side)),"Readouts overlap");
            a.overlay.readouts("M\n1/125\nF4\nISO 8000\n+0.0 EV",SIDE.replace("单拍","连拍 Hi+"));
        });
        step(()->{
            check(bar.getText().toString().contains("8000")&&side.getText().toString().contains("Hi+"),"Values stale");
            tap(bar);
        });
        step(()->{check(!bar.isShown()&&side.isShown(),"Exposure tap");tap(side);});
        step(()->{check(!bar.isShown()&&!side.isShown(),"Clean preview");a.immersive();});
        step(()->tap(find("参数")));
        step(()->{check(bar.getText().toString().contains("8000"),"Restore exposure");tap(find("状态"));});
        step(()->{
            check(side.getText().toString().contains("Hi+"),"Restore side");
            a.overlay.readouts("","");
            check(!bar.isShown()&&!side.isShown(),"Readouts leaked into photo review");
        });
    }
    private LibraryDialog testLibrary;
    private View nextPage,previousPage;
    private static Field dialogField(String name)throws ReflectiveOperationException{
        Field f=LibraryDialog.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
    private void openTestLibrary(String prefix){
        check(a.manager==null,"Library already open");
        testLibrary=new LibraryDialog(a,false);
        try{
            // Filter before showing anything. The regular filter buttons persist
            // user settings, so only change the temporary dialog's in-memory state.
            dialogField("favorites").setBoolean(testLibrary,false);
            ((View)dialogField("shelf").get(testLibrary)).setVisibility(View.GONE);
            ((EditText)dialogField("query").get(testLibrary)).setText(prefix);
            nextPage=(View)dialogField("next").get(testLibrary);
            previousPage=(View)dialogField("previous").get(testLibrary);
        }catch(ReflectiveOperationException e){throw new AssertionError("Library controls unavailable");}
        a.manager=testLibrary;
        testLibrary.show();
        a.updateLookIcons();
    }
    private void exerciseLibrary()throws Throwable{
        String prefix="FrameLUT-"+UUID.randomUUID();
        Path directory=Files.createTempDirectory(a.getCacheDir().toPath(),"lut-pages-");
        List<Path> files=new ArrayList<>();
        Map<String,Look> synthetic=new LinkedHashMap<>();
        List<List<String>> pages=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        byte[] cube=("LUT_3D_SIZE 2\n0 0 0\n1 0 0\n0 1 0\n1 1 0\n0 0 1\n1 0 1\n0 1 1\n1 1 1\n")
                .getBytes(StandardCharsets.US_ASCII);
        try{
            for(int i=0;i<137;i++){
                Path file=directory.resolve(prefix+"-"+i+".cube");
                files.add(file);
                Files.write(file,cube,StandardOpenOption.CREATE_NEW);
                Look look=new Look(file.toFile());
                synthetic.put(look.id,look);
            }
            step(()->{
                check(Collections.disjoint(a.looks.keySet(),synthetic.keySet()),"Synthetic key collision");
                a.looks.putAll(synthetic);
                openTestLibrary(prefix);
            });
            for(int i=0;i<3;i++){
                final int index=i;
                step(()->{
                    List<String> ids=new ArrayList<>(testLibrary.pageLookIds());
                    check(ids.size()==(index==2?17:60),"Unexpected LUT page size");
                    for(String id:ids)check(synthetic.containsKey(id)&&seen.add(id),"Foreign or duplicate LUT");
                    pages.add(ids);
                    check(previousPage.isEnabled()==(index>0)&&nextPage.isEnabled()==(index<2),"Wrong page limits");
                    if(index<2)check(nextPage.isShown()&&nextPage.performClick(),"Next page unavailable");
                });
            }
            check(seen.equals(synthetic.keySet()),"Missing LUTs");
            a.thumbs.submit(()->{}).get(20,TimeUnit.SECONDS);
            waitForIdleSync();
            step(()->{
                for(String id:pages.get(2))check(a.swatches.get(id)!=null,"Missing last-page preview");
            });
            for(int i=1;i>=0;i--){
                final int index=i;
                step(()->check(previousPage.isShown()&&previousPage.performClick(),"Previous page unavailable"));
                step(()->check(pages.get(index).equals(new ArrayList<>(testLibrary.pageLookIds())),"Page order changed"));
            }
        }finally{
            runOnMainSync(()->{
                if(testLibrary!=null)testLibrary.dismiss();
                if(a.manager==testLibrary)a.manager=null;
                a.thumbSeq++;
                for(Look look:synthetic.values())if(a.looks.get(look.id)==look){
                    a.removeLook(look);a.swatches.remove(look.id);
                }
                testLibrary=null;previousPage=nextPage=null;
            });
            try{
                // Wait out any decoder that had opened a test file before cancellation.
                a.thumbs.submit(()->{}).get(20,TimeUnit.SECONDS);
                for(Look look:synthetic.values())a.lookStore.drop(look);
            }finally{
                for(Path file:files)Files.deleteIfExists(file);
                Files.deleteIfExists(directory);
            }
        }
    }
    @Override public void onCreate(Bundle extras){super.onCreate(extras);start();}
    @Override public void onStart(){
        Bundle result=new Bundle();
        try{
            a=(MainActivity)startActivitySync(new Intent(getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            waitForIdleSync();SystemClock.sleep(1000);
            int requested=a.getRequestedOrientation();
            try{exercise(true);exercise(false);exerciseLibrary();}
            finally{runOnMainSync(()->a.setRequestedOrientation(requested));}
            result.putString("stream","PASS: landscape and portrait extras placement, toolbar fade and restore, independent readouts, 137 LUTs across three pages, reverse paging and thumbnail decoding");
            finish(Activity.RESULT_OK,result);
        }catch(Throwable e){
            result.putString("stream","FAIL: "+e.getClass().getSimpleName()+" "+e.getMessage()+hit);
            finish(Activity.RESULT_CANCELED,result);
        }
    }
}
