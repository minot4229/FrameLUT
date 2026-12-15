package studio.framelut;

import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.util.*;

import static studio.framelut.Panel.*;

/** All choices are local to this photo and this dialog until Apply. */
final class LookBubbles extends Dialog implements PhotoView.Events {
    private static final String SCENES="bubble_scenes";
    private final MainActivity a;
    private final Bitmap still;
    private final PhotoView preview;
    private final TextView mode,title,value,hint,apply;
    private final SeekBar slider;
    private final List<Look> all,bag=new ArrayList<>();
    private final Map<Look,Integer> levels=new HashMap<>();
    private final Set<Look> failed=new HashSet<>();
    final BubbleField field;
    Look active;
    List<Look> recommended=Collections.emptyList();
    private SceneGuide scene;
    private volatile int epoch;
    private volatile boolean closed;
    private boolean guided,interacted,ready;
    // Only accessed by the serial color worker.
    private Bitmap base;

    LookBubbles(MainActivity activity,boolean random){
        super(activity,android.R.style.Theme_Material_NoActionBar);
        a=activity;still=a.original;
        guided=a.prefs.getBoolean(SCENES,true);
        LinkedHashSet<Look> order=new LinkedHashSet<>(a.library.strip());
        order.addAll(a.looks.values());
        all=new ArrayList<>(order);
        active=a.chosen;levels.put(active,a.amount);
        getWindow().setBackgroundDrawable(a.box(BG,0,0));
        LinearLayout root=a.group(true);root.setBackgroundColor(BG);
        LinearLayout bar=a.add(root,a.group(false),MATCH,50,0);
        a.pad(bar,10,0);
        button(bar,"返回",56,this::dismiss);
        a.gap(bar,10);
        TextView heading=a.add(bar,a.label("气泡试色",17,TEXT,true),0,MATCH,1);
        a.ellipsis(heading);
        mode=button(bar,"场景推荐",98,()->switchMode());
        a.gap(bar,7);
        apply=button(bar,"应用",60,this::commit);
        apply.setContentDescription("应用调色");
        apply.setTextColor(BG);apply.setBackground(a.box(ACCENT,19,0));

        LinearLayout panes=a.add(root,a.group(false),MATCH,0,1);
        preview=new PhotoView(a,this);
        preview.setContentDescription("调色预览，长按对比原图，双击放大，左右划切换 LUT");
        LinearLayout browser=a.group(true);
        hint=a.add(browser,a.label("",12,MUTED,false),MATCH,34,0);
        hint.setGravity(Gravity.CENTER);a.pad(hint,8,0);a.ellipsis(hint);
        field=a.add(browser,new BubbleField(a,this),MATCH,0,1);
        panes.addView(preview);panes.addView(browser);
        Runnable arrange=()->{
            boolean wide=a.landscape();
            panes.setOrientation(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
            preview.setLayoutParams(new LinearLayout.LayoutParams(wide?0:MATCH,wide?MATCH:0,wide?1.14f:1f));
            browser.setLayoutParams(new LinearLayout.LayoutParams(wide?0:MATCH,wide?MATCH:0,wide?1f:1.13f));
        };
        arrange.run();
        root.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if((panes.getOrientation()==LinearLayout.HORIZONTAL)!=a.landscape())panes.post(arrange);
        });
        LinearLayout controls=a.add(root,a.group(false),MATCH,58,0);
        controls.setBackgroundColor(PANEL);a.pad(controls,12,0);
        TextView shuffle=button(controls,"随机",76,this::shuffle);
        shuffle.setContentDescription("随机 LUT");
        shuffle.setCompoundDrawablesWithIntrinsicBounds(R.drawable.shuffle,0,0,0);
        shuffle.setCompoundDrawablePadding(a.dp(4));a.pad(shuffle,10,0);
        a.gap(controls,10);
        title=a.add(controls,a.label("",13,TEXT,true),0,MATCH,1);
        a.ellipsis(title);
        slider=a.add(controls,new SeekBar(a),0,MATCH,1.12f);
        slider.setMax(100);slider.setContentDescription("气泡试色强度");
        slider.setThumbTintList(ColorStateList.valueOf(ACCENT));
        slider.setProgressTintList(ColorStateList.valueOf(ACCENT));
        value=a.add(controls,a.label("",13,ACCENT,true),42,MATCH,0);
        value.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){}
            public void onProgressChanged(SeekBar s,int p,boolean user){
                if(!user||active==Look.ORIGINAL)return;
                interacted=true;levels.put(active,p);value.setText(p+"%");preview.amount(p);
                field.strengthChanged(active);
            }
        });
        setContentView(root);
        setOnDismissListener(d->{
            closed=true;epoch++;
            if(a.bubbles==this)a.bubbles=null;
            if(!a.closed)a.scheduleLookIcons();
        });
        preview.show(still,a.rendered,a.amount);
        configure();
        analyze();
        if(random)shuffle();else select(active,false);
    }
    private TextView button(LinearLayout bar,String text,int w,Runnable fn){
        TextView view=a.add(bar,a.pill(text,TEXT,SOFT,fn),w,37,0);a.pad(view,4,0);return view;
    }
    @Override public void show(){
        prepareDialog(getWindow());super.show();
        getWindow().setLayout(MATCH,MATCH);focusDialog(getWindow());
    }
    @Override public void onWindowFocusChanged(boolean focus){
        super.onWindowFocusChanged(focus);if(focus)hideBars(getWindow());
    }
    private static Bitmap scaled(Bitmap src,int edge){
        int w=src.getWidth(),h=src.getHeight();
        float f=Math.min(1,edge/(float)Math.max(w,h));
        return Bitmap.createScaledBitmap(src,Math.max(1,Math.round(w*f)),Math.max(1,Math.round(h*f)),true);
    }
    private void analyze(){
        a.colors.execute(()->{
            if(closed||a.closed)return;
            try{
                Bitmap sample=scaled(still,112);
                int w=sample.getWidth(),h=sample.getHeight();
                int[] pixels=new int[w*h];sample.getPixels(pixels,0,w,0,0,w,h);
                if(sample!=still)sample.recycle();
                SceneGuide result=SceneGuide.analyze(pixels,w,h);
                List<Look> ordered=new ArrayList<>(all);
                ordered.remove(Look.ORIGINAL);
                Map<Look,Integer> scores=new HashMap<>();
                for(Look look:ordered){
                    if(closed||a.closed)return;
                    scores.put(look,result.score(look,a.library.style(look)));
                }
                ordered.sort((x,y)->Integer.compare(scores.get(y),scores.get(x)));
                List<Look> best=new ArrayList<>(ordered.subList(0,Math.min(3,ordered.size())));
                a.post(()->{
                    if(closed)return;
                    scene=result;recommended=best;
                    if(guided&&!interacted&&!best.isEmpty())select(best.get(0),false);
                    configure();
                });
            }catch(RuntimeException|OutOfMemoryError e){
                a.post(()->{if(!closed)hint.setText("场景分析失败，仍可手动试色");});
            }
        });
    }
    private void switchMode(){
        guided=!guided;
        a.prefs.edit().putBoolean(SCENES,guided).apply();
        if(guided&&!recommended.isEmpty())select(recommended.get(0),false);
        configure();
    }
    private void configure(){
        mode.setSelected(guided);mode.setText(guided?"✓ 场景推荐":"场景推荐");
        mode.setBackground(a.box(guided?0xff402a23:SOFT,19,guided?ACCENT:0));
        mode.setTextColor(guided?ACCENT:TEXT);
        hint.setText(!guided?"全部 "+(all.size()-1)+" 款  ·  拖动浏览，双指缩放":
            scene==null?"正在分析原图…":scene.title+"   ·   "+scene.reason);
        LinkedHashSet<Look> items=new LinkedHashSet<>();
        if(guided)items.addAll(recommended);
        items.add(active);items.addAll(all);
        field.arrange(new ArrayList<>(items),guided?recommended:Collections.emptyList());
    }
    int level(Look look){
        Integer p=levels.get(look);
        if(p==null){p=a.library.strength(look);levels.put(look,p);}
        return p;
    }
    private void shuffle(){
        bag.remove(active);
        if(bag.isEmpty()){
            for(Look l:all)if(l!=active&&l!=Look.ORIGINAL&&!failed.contains(l))bag.add(l);
            if(bag.isEmpty()){a.toast("暂无其他可用的 LUT");return;}
            Collections.shuffle(bag);
        }
        pick(bag.remove(bag.size()-1));
    }
    void pick(Look look){interacted=true;select(look,true);}
    private void select(Look look,boolean animate){
        final int ticket=++epoch;
        active=look;
        if(animate)field.center(look,true);
        title.setText(look.name.replaceFirst("^\\d{2} \\S+成 ",""));title.setContentDescription(look.name);
        title.setTooltipText(look.name);
        slider.setEnabled(look!=Look.ORIGINAL);slider.setProgress(level(look));
        value.setText(look==Look.ORIGINAL?"—":level(look)+"%");
        enableApply(false);
        if(look==Look.ORIGINAL){
            preview.show(still,null,0);enableApply(true);return;
        }
        a.colors.execute(()->{
            if(closed||ticket!=epoch||a.closed)return;
            try{
                if(base==null)base=scaled(still,1440);
                Look table=a.lookStore.resolve(look);
                Bitmap image=PhotoStore.render(base,table,()->closed||a.closed||ticket!=epoch);
                if(image==null)return;
                a.post(()->{
                    if(closed||ticket!=epoch){image.recycle();return;}
                    preview.show(base,image,level(look));enableApply(true);
                });
            }catch(IOException|RuntimeException|OutOfMemoryError e){
                a.post(()->{
                    if(closed||ticket!=epoch)return;
                    failed.add(look);bag.remove(look);
                    title.setText("载入失败");slider.setEnabled(false);
                    preview.show(still,null,0);a.toast("无法试用 "+look.name+"，请换一款");
                });
            }
        });
    }
    private void enableApply(boolean enabled){
        ready=enabled;apply.setEnabled(enabled);apply.setAlpha(enabled?1f:.45f);
    }
    private void commit(){
        if(!ready)return;
        if(a.original!=still||a.waiting||a.monitor.showing()||a.looks.get(active.id)!=active){
            a.toast("照片或色表已变化，请重新试色");dismiss();return;
        }
        a.choose(active,level(active));dismiss();
    }
    @Override public void immersive(){field.center(active,true);}
    @Override public boolean slideControls(float d,boolean release){return false;}
    @Override public void moveLook(int step){pick(field.next(active,step));}
}
