package studio.framelut;

import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import static studio.framelut.Panel.*;

/** Compare a frozen still. Only the page on screen is graded and retained. */
final class LookCompare extends Dialog {
    private final MainActivity a;
    private final Bitmap still;
    private final List<Look> looks;
    private final Map<Look,Integer> levels=new HashMap<>();
    private final Map<Look,Bitmap> images=new HashMap<>();
    private final TextView two,nine,split,title,prev,next,pageText,apply,value,save;
    private final SeekBar slider;
    private final Board board;
    private int page,side=3;
    private Look active,reference;
    private volatile int epoch;
    private boolean binding;
    private float zoom=1,offsetX,offsetY,wipe=.5f;
    private final Set<Look> failed=new HashSet<>();

    LookCompare(MainActivity activity){
        super(activity,android.R.style.Theme_Material_NoActionBar);
        a=activity;still=a.original;
        LinkedHashSet<Look> ordered=new LinkedHashSet<>(a.library.strip());
        ordered.addAll(a.looks.values());looks=new ArrayList<>(ordered);
        active=a.chosen;
        levels.put(active,a.amount);
        reference=active==Look.ORIGINAL?looks.get(1):Look.ORIGINAL;
        page=looks.indexOf(active)/9;
        Window w=getWindow();w.setBackgroundDrawable(a.box(BG,0,0));
        LinearLayout root=a.group(true);root.setBackgroundColor(BG);
        LinearLayout top=a.add(root,a.group(false),MATCH,50,0);a.pad(top,8,0);
        button(top,"返回",this::dismiss);
        a.gap(top,5);
        two=button(top,"四格",()->mode(2));
        nine=button(top,"九格",()->mode(3));
        split=button(top,"A/B",()->mode(1));
        a.add(top,new Space(a),0,1,1);
        save=button(top,"存图",this::saveSheet);
        save.setContentDescription("保存试色对比图");
        apply=button(top,"应用",this::commit);
        apply.setBackground(a.box(ACCENT,19,0));apply.setTextColor(BG);
        board=a.add(root,new Board(),MATCH,0,1);
        LinearLayout nav=a.add(root,a.group(false),MATCH,42,0);a.pad(nav,8,0);
        prev=button(nav,"上一页",()->step(-1));
        pageText=a.add(nav,a.label("",12,MUTED,false),0,MATCH,1);
        pageText.setGravity(Gravity.CENTER);a.ellipsis(pageText);
        next=button(nav,"下一页",()->step(1));
        LinearLayout footer=a.add(root,a.group(false),MATCH,52,0);
        footer.setBackgroundColor(PANEL);a.pad(footer,12,0);
        title=a.add(footer,a.label("",13,TEXT,true),0,MATCH,1);
        a.ellipsis(title);
        slider=a.add(footer,new SeekBar(a),0,MATCH,1.4f);
        slider.setContentDescription("试色强度");slider.setMax(100);
        slider.setThumbTintList(ColorStateList.valueOf(ACCENT));
        slider.setProgressTintList(ColorStateList.valueOf(ACCENT));
        value=a.add(footer,a.label("",13,ACCENT,true),44,MATCH,0);
        value.setGravity(Gravity.CENTER_VERTICAL|Gravity.END);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){}
            public void onProgressChanged(SeekBar s,int p,boolean user){
                if(!binding&&user&&active!=Look.ORIGINAL){
                    levels.put(active,p);value.setText(p+"%");board.invalidate();
                }
            }
        });
        setContentView(root);
        setOnDismissListener(d->{epoch++;images.clear();a.comparison=null;});
        loadPage();
    }
    @Override public void show(){
        prepareDialog(getWindow());super.show();
        getWindow().setLayout(MATCH,MATCH);focusDialog(getWindow());
    }
    @Override public void onWindowFocusChanged(boolean focus){
        super.onWindowFocusChanged(focus);if(focus)hideBars(getWindow());
    }
    private TextView button(LinearLayout parent,String name,Runnable action){
        TextView t=a.add(parent,a.pill(name,TEXT,SOFT,action),WRAP,36,0);
        a.pad(t,a.getResources().getConfiguration().smallestScreenWidthDp<370?6:9,0);a.gap(parent,3);return t;
    }
    private int level(Look look){
        Integer p=levels.get(look);
        if(p==null){p=a.library.strength(look);levels.put(look,p);}
        return p;
    }
    private void commit(){
        if(a.original!=still){a.toast("照片已更新，请重新试色");dismiss();return;}
        if(!images.containsKey(active))return;
        a.choose(active,level(active));dismiss();
    }
    private void saveSheet(){
        if(!save.isEnabled())return;
        try{
            Bitmap image=board.snapshot();
            a.io.execute(()->{
                try{
                    PhotoPicks.writeJpeg(a,image,new java.util.concurrent.atomic.AtomicBoolean());
                    a.post(()->a.toast("对比图已保存到相册 FrameLUT"));
                }catch(IOException|RuntimeException|OutOfMemoryError failure){
                    a.post(()->a.toast("无法保存对比图，请检查可用空间"));
                }finally{image.recycle();}
            });
        }catch(OutOfMemoryError error){a.toast("内存不足，无法生成对比图");}
    }
    private int pages(){return (looks.size()+side*side-1)/(side*side);}
    private void mode(int n){
        if(side==n)return;
        side=n;page=looks.indexOf(active)/(n*n);
        loadPage();
    }
    // In split mode, rotate the B candidate while keeping A pinned.
    private void step(int direction){
        if(side==1){
            int i=looks.indexOf(active);
            do{i=(i+direction+looks.size())%looks.size();}while(looks.get(i)==reference);
            active=looks.get(i);
        }else{
            page=Math.max(0,Math.min(pages()-1,page+direction));
            // Paging should not replace the last explicitly chosen A/B reference.
        }
        loadPage();
    }
    private void select(Look look){
        if(active!=look){reference=active;active=look;}
        update();
    }
    private void update(){
        for(TextView b:new TextView[]{two,nine,split}){
            boolean chosen=b==(side==1?split:side==2?two:nine);
            b.setSelected(chosen);b.setTextColor(chosen?ACCENT:TEXT);
            b.setBackground(a.box(chosen?0xff402a23:SOFT,18,chosen?ACCENT:0));
        }
        boolean ab=side==1;
        prev.setText(ab?"上一个":"上一页");next.setText(ab?"下一个":"下一页");
        prev.setContentDescription(prev.getText());next.setContentDescription(next.getText());
        prev.setEnabled(ab||page>0);next.setEnabled(ab||page+1<pages());
        prev.setAlpha(prev.isEnabled()?1f:.35f);next.setAlpha(next.isEnabled()?1f:.35f);
        pageText.setText(ab?"拖动分界线 · 点左图交换 A/B":(page+1)+" / "+pages()+"  ·  连选两款再点 A/B");
        title.setText((ab?"B   ":"")+active.name);
        title.setContentDescription(title.getText());
        binding=true;slider.setProgress(level(active));binding=false;
        slider.setEnabled(active!=Look.ORIGINAL&&images.containsKey(active));
        save.setEnabled(images.size()==visible().size());save.setAlpha(save.isEnabled()?1f:.45f);
        value.setText(active==Look.ORIGINAL?"—":level(active)+"%");
        apply.setEnabled(images.containsKey(active));apply.setAlpha(apply.isEnabled()?1f:.45f);
        board.invalidate();
    }
    private List<Look> visible(){
        if(side==1)return Arrays.asList(reference,active);
        int start=page*side*side;
        return looks.subList(start,Math.min(looks.size(),start+side*side));
    }
    private void loadPage(){
        final int ticket=++epoch;
        failed.clear();images.clear();update();
        List<Look> items=new ArrayList<>(visible());
        final int max=side==1?1440:side==2?840:600;
        // Serialize with the normal photo renderer. A fast page change invalidates
        // pending work without retaining old pages or touching the live monitor.
        a.colors.execute(()->{
            try{
                if(ticket!=epoch||a.closed)return;
                float f=Math.min(1,max/(float)Math.max(still.getWidth(),still.getHeight()));
                Bitmap base=Bitmap.createScaledBitmap(still,Math.max(1,Math.round(still.getWidth()*f)),
                    Math.max(1,Math.round(still.getHeight()*f)),true);
                for(Look l:items){
                    if(ticket!=epoch||a.closed)return;
                    try{
                        Bitmap image=PhotoStore.render(base,a.lookStore.resolve(l),()->ticket!=epoch||a.closed);
                        if(image==null)return;
                        a.post(()->{if(ticket==epoch){images.put(l,image);update();}});
                    }catch(IOException|RuntimeException bad){
                        a.post(()->{if(ticket==epoch){failed.add(l);update();}});
                    }
                }
            }catch(OutOfMemoryError memory){
                a.post(()->{if(ticket==epoch){a.toast("内存不足，请关闭其他应用后重试");dismiss();}});
            }
        });
    }

    private final class Board extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        final GestureDetector gestures;
        final ScaleGestureDetector pinch;
        boolean dragging,multi;
        // Fit a compact matrix around the photographs instead of separating rows
        // with large letterboxes when the phone and the still have opposite shapes.
        float band(){return a.dp(side==1?30:23);}
        float tileHeight(){
            float h=getHeight()/(float)side;
            float fit=(float)getWidth()/side*still.getHeight()/still.getWidth()+band();
            return Math.min(h,Math.max(a.dp(66),fit));
        }
        float startY(){return (getHeight()-tileHeight()*side)/2;}
        Bitmap snapshot(){
            int width=getWidth(),height=Math.max(1,Math.round(tileHeight()*side));
            float scale=Math.min(1,2160f/Math.max(width,height));
            Bitmap out=Bitmap.createBitmap(Math.max(1,Math.round(width*scale)),Math.max(1,Math.round(height*scale)),Bitmap.Config.ARGB_8888);
            Canvas c=new Canvas(out);c.drawColor(BG);c.scale(scale,scale);
            drawImages(c,true);
            return out;
        }
        Board(){
            super(a);setBackgroundColor(0xff08090b);
            setContentDescription("LUT 对比，轻点选择，双击或双指同步缩放");
            pinch=new ScaleGestureDetector(a,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
                @Override public boolean onScale(ScaleGestureDetector d){
                    zoom=Math.max(1,Math.min(5,zoom*d.getScaleFactor()));
                    clamp();invalidate();return true;
                }
            });
            pinch.setQuickScaleEnabled(false);
            gestures=new GestureDetector(a,new GestureDetector.SimpleOnGestureListener(){
                @Override public boolean onDown(MotionEvent e){return true;}
                @Override public boolean onSingleTapConfirmed(MotionEvent e){
                    if(multi||e.getY()<startY()||e.getY()>getHeight()-startY())return false;
                    if(side==1){
                        if(e.getX()<wipe*getWidth()){select(reference);wipe=1-wipe;invalidate();}
                    }else{
                        int col=(int)(side*e.getX()/getWidth()),row=(int)((e.getY()-startY())/tileHeight());
                        int slot=row*side+col;
                        if(slot>=0&&slot<visible().size())select(visible().get(slot));
                    }
                    return true;
                }
                @Override public boolean onDoubleTap(MotionEvent e){
                    zoom=zoom>1?1:2.5f;offsetX=offsetY=0;invalidate();return true;
                }
                @Override public boolean onScroll(MotionEvent e,MotionEvent t,float dx,float dy){
                    if(!multi&&zoom>1){
                        offsetX-=dx*side/getWidth();offsetY-=dy/tileHeight();clamp();invalidate();
                    }
                    return true;
                }
            });
        }
        private void clamp(){
            float limit=(zoom-1)/2;
            offsetX=Math.max(-limit,Math.min(limit,offsetX));
            offsetY=Math.max(-limit,Math.min(limit,offsetY));
        }
        @Override public boolean onTouchEvent(MotionEvent e){
            int action=e.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){
                multi=false;dragging=side==1&&Math.abs(e.getX()-wipe*getWidth())<a.dp(24);
            }
            if(e.getPointerCount()>1){multi=true;dragging=false;}
            pinch.onTouchEvent(e);
            if(dragging){
                wipe=Math.max(.05f,Math.min(.95f,e.getX()/getWidth()));invalidate();
                if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)dragging=false;
            }else gestures.onTouchEvent(e);
            return true;
        }
        @Override protected void onDraw(Canvas c){
            c.save();c.translate(0,startY());drawImages(c,false);c.restore();
        }
        private void drawImages(Canvas c,boolean output){
            float w=getWidth()/(float)side,h=tileHeight();
            List<Look> list=visible();
            for(int i=0;i<list.size();i++){
                Look look=list.get(i);
                float x=side==1?0:(i%side)*w,y=side==1?0:(i/side)*h;
                c.save();c.translate(x,y);
                if(side==1)c.clipRect(i==0?0:w*wipe,0,i==0?w*wipe:w,h);
                else c.clipRect(1,1,w-1,h-1);
                int band=a.dp(side==1?30:23);
                float frameH=Math.max(1,h-band);
                c.save();c.clipRect(0,0,w,frameH);
                float scale=Math.min(w/still.getWidth(),frameH/still.getHeight())*zoom;
                float dw=still.getWidth()*scale,dh=still.getHeight()*scale;
                float dx=Math.max(0,(dw-w)/2),dy=Math.max(0,(dh-frameH)/2);
                float cx=w/2+Math.min(dx,Math.max(-dx,offsetX*w));
                float cy=frameH/2+Math.min(dy,Math.max(-dy,offsetY*frameH));
                RectF box=new RectF(cx-dw/2,cy-dh/2,cx+dw/2,cy+dh/2);
                paint.setAlpha(255);c.drawBitmap(still,null,box,paint);
                Bitmap result=images.get(look);
                if(result!=null&&look!=Look.ORIGINAL){
                    paint.setAlpha((level(look)*255+50)/100);c.drawBitmap(result,null,box,paint);
                }
                c.restore();
                if(side!=1){
                    caption(c,look,0,w,h,band,"");
                    if(look==active&&!output){
                        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(a.dp(2));
                        paint.setColor(ACCENT);float pad=a.dp(1);
                        c.drawRect(pad,pad,w-pad,h-pad,paint);paint.setStyle(Paint.Style.FILL);
                    }
                }
                c.restore();
            }
            if(side==1){
                int band=a.dp(30);
                caption(c,reference,0,w/2,h,band,"A  ");caption(c,active,w/2,w,h,band,"B  ");
                float x=wipe*w;
                paint.setColor(Color.WHITE);paint.setStrokeWidth(a.dp(1.5f));
                c.drawLine(x,0,x,h-band,paint);
                if(output)return;
                paint.setColor(ACCENT);c.drawCircle(x,(h-band)/2,a.dp(14),paint);
                paint.setColor(BG);paint.setTextSize(a.dp(17));paint.setTextAlign(Paint.Align.CENTER);
                c.drawText("↔",x,(h-band)/2+a.dp(5),paint);
            }
        }
        private void caption(Canvas c,Look l,float start,float end,float h,float band,String prefix){
            paint.setColor(l==active?0xff402a23:PANEL);c.drawRect(start,h-band,end,h,paint);
            paint.setColor(l==active?ACCENT:TEXT);paint.setTextSize(a.dp(side==1?13:11));
            paint.setTextAlign(Paint.Align.CENTER);
            String note=failed.contains(l)?"  失败":!images.containsKey(l)?" …":l==Look.ORIGINAL?"":"  "+level(l)+"%";
            String name=TextUtils.ellipsize(l.name,new android.text.TextPaint(paint),
                Math.max(0,end-start-a.dp(10)-paint.measureText(prefix+note)),TextUtils.TruncateAt.END).toString();
            c.drawText(prefix+name+note,(start+end)/2,h-(band+paint.ascent()+paint.descent())/2,paint);
        }
    }
}
