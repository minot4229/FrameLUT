package studio.framelut;

import android.animation.ValueAnimator;
import android.graphics.*;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import java.util.*;

import static studio.framelut.Panel.*;

/** A pannable hexagonal field. Each visible circle is a real focusable button. */
final class BubbleField extends ViewGroup {
    private static final float ROW=.8660254f;
    private static final float[] DX={.5f,1,.5f,-.5f,-1,-.5f},DY={-ROW,0,ROW,ROW,0,-ROW};
    private final MainActivity a;
    private final LookBubbles owner;
    private final ScaleGestureDetector pinch;
    private final GestureDetector drag;
    private final Map<String,Circle> visible=new LinkedHashMap<>();
    private final Map<Look,PointF> coords=new HashMap<>();
    private List<Look> items=Collections.emptyList(),ranked=Collections.emptyList();
    private final ValueAnimator travel=ValueAnimator.ofFloat(0,1);
    private float cx,cy,zoom=1,step;
    private boolean moving,multi;
    private int pass;
    private BitmapShader raw;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final Shader shading=new RadialGradient(-6,-11,57,
        new int[]{0x14ffffff,0x00000000,0x09000000,0x44000000},
        new float[]{0,.65f,.83f,1},Shader.TileMode.CLAMP);

    BubbleField(MainActivity activity,LookBubbles dialog){
        super(activity);
        a=activity;owner=dialog;
        setBackgroundColor(Color.BLACK);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        travel.setInterpolator(new DecelerateInterpolator(1.7f));
        pinch=new ScaleGestureDetector(a,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector d){
                float next=Math.max(.82f,Math.min(1.42f,zoom*d.getScaleFactor()));
                float delta=(1-zoom/next)/step;
                offset(cx+(d.getFocusX()-getWidth()/2f)*delta,cy+(d.getFocusY()-getHeight()/2f)*delta);
                zoom=next;return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        drag=new GestureDetector(a,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){return true;}
            @Override public boolean onScroll(MotionEvent first,MotionEvent last,float dx,float dy){
                moving=true;
                if(!multi)offset(cx+dx/step,cy+dy/step);
                return true;
            }
            @Override public boolean onFling(MotionEvent first,MotionEvent last,float vx,float vy){
                if(!multi)pan(cx-vx*.09f/step,cy-vy*.09f/step,360);
                return true;
            }
        });
        drag.setIsLongpressEnabled(false);
    }
    void arrange(List<Look> order,List<Look> recommendations){
        items=order;ranked=recommendations;
        coords.clear();
        coords.put(items.get(0),new PointF());
        // Fill concentric hexagons. Spread a partial last ring around all six sides.
        for(int start=1,r=1;start<items.size();r++){
            int n=Math.min(6*r,items.size()-start);
            for(int j=0;j<n;j++){
                int p=n==6&&r==1?(j%2)*3+j/2:j*6*r/n;
                float x=-r,y=0;
                for(int k=0;p>0;k++,p-=r){
                    x+=DX[k]*Math.min(r,p);y+=DY[k]*Math.min(r,p);
                }
                coords.put(items.get(start+j),new PointF(x,y));
            }
            start+=n;
        }
        removeAllViews();visible.clear();
        center(owner.active,false);
    }
    Look next(Look active,int delta){
        return items.get(Math.floorMod(items.indexOf(active)+delta,items.size()));
    }
    void center(Look look,boolean animate){
        PointF p=coords.get(look);
        if(p==null)return;
        travel.cancel();
        if(animate&&Math.hypot(cx-p.x,cy-p.y)<6)pan(p.x,p.y,230);
        else offset(p.x,p.y);
    }
    private void pan(float x,float y,long duration){
        final float fromX=cx,fromY=cy;
        travel.cancel();travel.removeAllUpdateListeners();
        travel.addUpdateListener(v->{
            float t=(float)v.getAnimatedValue();
            offset(fromX+(x-fromX)*t,fromY+(y-fromY)*t);
        });
        travel.setDuration(duration);travel.start();
    }
    private void offset(float x,float y){
        // Keep at least one bubble near the center even on a very fast fling.
        float best=Float.MAX_VALUE;
        PointF near=null;
        for(PointF p:coords.values()){
            float dx=p.x-x,dy=p.y-y,d=dx*dx+dy*dy;
            if(d<best){best=d;near=p;}
            if(best<.5f)break;
        }
        if(near!=null&&best>1.21f){
            float t=1.1f/(float)Math.sqrt(best);
            x=near.x+(x-near.x)*t;y=near.y+(y-near.y)*t;
        }
        cx=x;cy=y;requestLayout();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN){
            travel.cancel();moving=multi=false;
        }
        if(e.getPointerCount()>1)multi=true;
        pinch.onTouchEvent(e);drag.onTouchEvent(e);
        return super.dispatchTouchEvent(e);
    }
    @Override public boolean onInterceptTouchEvent(MotionEvent e){return moving||multi;}
    @Override public boolean onTouchEvent(MotionEvent e){return true;}
    @Override protected void onDetachedFromWindow(){travel.cancel();super.onDetachedFromWindow();}
    @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
        if(r<=l||b<=t)return;
        BubbleLens lens=new BubbleLens(r-l,b-t,getResources().getDisplayMetrics().density,zoom);
        step=lens.step;
        pass++;
        boolean added=false;
        for(Look item:items){
            PointF p=coords.get(item);
            if(!lens.project(p.x-cx,p.y-cy))continue;
            int d=Math.round(lens.diameter);
            int left=Math.round(lens.x-d/2f),top=Math.round(lens.y-d/2f);
            Circle circle=visible.get(item.id);
            if(circle==null){
                circle=new Circle(item,ranked.indexOf(item)+1);
                addViewInLayout(circle,-1,new LayoutParams(d,d),true);
                visible.put(item.id,circle);added=true;
            }
            circle.pass=pass;
            circle.setSelected(item==owner.active);
            int spec=MeasureSpec.makeMeasureSpec(d,MeasureSpec.EXACTLY);
            circle.measure(spec,spec);circle.layout(left,top,left+d,top+d);
        }
        for(Iterator<Circle> it=visible.values().iterator();it.hasNext();){
            Circle circle=it.next();
            if(circle.pass!=pass){removeViewInLayout(circle);it.remove();}
        }
        if(added)a.scheduleLookIcons();
    }
    void visibleIds(Set<String> ids){
        ids.add(Look.ORIGINAL.id);ids.add(owner.active.id);ids.addAll(visible.keySet());
    }
    void swatch(String id,Bitmap bitmap){
        if(id.equals(Look.ORIGINAL.id)){
            raw=shader(bitmap);
            for(Circle c:visible.values())c.invalidate();
        }
        Circle c=visible.get(id);
        if(c!=null){c.thumb=shader(bitmap);c.invalidate();}
    }
    void strengthChanged(Look look){
        Circle c=visible.get(look.id);if(c!=null)c.invalidate();
    }
    private static BitmapShader shader(Bitmap image){
        if(image==null)return null;
        BitmapShader s=new BitmapShader(image,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
        Matrix m=new Matrix();
        float f=94f/Math.min(image.getWidth(),image.getHeight());
        m.setScale(f,f);m.postTranslate(-image.getWidth()*f/2,-image.getHeight()*f/2);
        s.setLocalMatrix(m);return s;
    }
    private final class Circle extends View {
        final Look look;
        final int rank;
        int pass;
        BitmapShader thumb;
        Circle(Look item,int n){
            super(a);look=item;rank=n;thumb=shader(a.swatches.get(item.id));
            setContentDescription((rank==0?"试用 ":"推荐 "+rank+" ")+item.name);
            setFocusable(true);setOnClickListener(v->owner.pick(item));
        }
        @Override protected void onDraw(Canvas canvas){
            canvas.save();
            float scale=getWidth()/100f*(isPressed()?.94f:1);
            canvas.translate(getWidth()*.5f,getHeight()*.5f);canvas.scale(scale,scale);
            float radius=isSelected()||isFocused()?43:47;
            paint.setShader(null);paint.setStyle(Paint.Style.FILL);paint.setColor(SOFT);
            canvas.drawCircle(0,0,radius,paint);
            if(thumb==null){
                paint.setColor(MUTED);paint.setTextSize(16);
                canvas.drawText("···",0,1,paint);
            }else{
                int alpha=(owner.level(look)*255+50)/100;
                if(raw!=null&&alpha<255){
                    paint.setShader(raw);canvas.drawCircle(0,0,radius,paint);
                }
                paint.setShader(thumb);paint.setAlpha(raw==null?255:alpha);
                canvas.drawCircle(0,0,radius,paint);
                paint.setShader(null);paint.setAlpha(255);
            }
            paint.setShader(shading);canvas.drawCircle(0,0,radius,paint);paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.1f);paint.setColor(0x44ffffff);
            canvas.drawCircle(0,0,radius-.55f,paint);
            if(isSelected()||isFocused()){
                paint.setStrokeWidth(3.6f);paint.setColor(ACCENT);canvas.drawCircle(0,0,48,paint);
            }
            paint.setStyle(Paint.Style.FILL);
            if(rank>0&&getWidth()>=a.dp(29)){
                paint.setColor(ACCENT);canvas.drawCircle(29,-30,12,paint);
                paint.setColor(BG);paint.setTextSize(16);canvas.drawText(String.valueOf(rank),29,-24.5f,paint);
            }
            canvas.restore();
        }
    }
}
