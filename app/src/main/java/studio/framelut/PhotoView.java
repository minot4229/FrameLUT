package studio.framelut;

import android.content.Context;
import android.graphics.*;
import android.view.*;

final class PhotoView extends View {
    interface Events {
        void immersive();
        boolean slideControls(float distance,boolean release);
        void moveLook(int step);
    }
    private final Events events;
    private final GestureDetector taps;
    private final ScaleGestureDetector scale;
    private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG|Paint.ANTI_ALIAS_FLAG);
    private final RectF dest=new RectF();
    private Bitmap source,graded;
    private float zoom=1,panX,panY;
    private int amount=100;
    private boolean comparing, multi,sliding,horizontal;
    private float startY;
    PhotoView(Context ctx,Events listener){
        super(ctx);events=listener;
        setBackgroundColor(0xff060709);
        setContentDescription("照片预览，轻点全屏，双击放大，长按对比，左右滑动切换 LUT");
        scale=new ScaleGestureDetector(ctx,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector d){
                setZoom(zoom*d.getScaleFactor(),d.getFocusX(),d.getFocusY());return true;
            }
        });
        scale.setQuickScaleEnabled(false);
        taps=new GestureDetector(ctx,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){return true;}
            @Override public boolean onDoubleTap(MotionEvent e){setZoom(zoom>1?1:2.5f,e.getX(),e.getY());return true;}
            @Override public boolean onSingleTapConfirmed(MotionEvent e){performClick();return true;}
            @Override public void onLongPress(MotionEvent e){if(!multi&&!sliding&&source!=null){comparing=true;performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);invalidate();}}
            @Override public boolean onScroll(MotionEvent e,MotionEvent t,float dx,float dy){
                if(!scale.isInProgress()&&zoom>1){panX-=dx;panY-=dy;invalidate();return true;}
                if(e==null||multi||comparing||source==null||horizontal)return false;
                float x=Math.abs(t.getX()-e.getX()),y=Math.abs(t.getY()-startY);
                if(!sliding&&x>=y){horizontal=true;return false;}
                if(sliding||y>1.2f*x)sliding=events.slideControls(y,false);
                return sliding;
            }
            @Override public boolean onFling(MotionEvent a,MotionEvent b,float vx,float vy){
                if(a==null||multi||sliding||zoom>1||Math.abs(vx)<=Math.abs(vy)||Math.abs(a.getX()-b.getX())<getWidth()*.1)return false;
                events.moveLook(vx>0?-1:1);return true;
            }
        });
    }
    @Override public boolean performClick(){super.performClick();if(source!=null)events.immersive();return true;}
    @Override public boolean onTouchEvent(MotionEvent e){
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN){multi=false;horizontal=false;startY=e.getY();}
        if(e.getPointerCount()>1)multi=true;
        scale.onTouchEvent(e);
        taps.onTouchEvent(e);
        if(e.getActionMasked()==MotionEvent.ACTION_UP||e.getActionMasked()==MotionEvent.ACTION_CANCEL||multi){
            if(sliding){
                boolean commit=!multi&&e.getActionMasked()==MotionEvent.ACTION_UP;
                events.slideControls(commit?Math.abs(e.getY()-startY):0,true);
                sliding=false;
            }
            if(comparing){comparing=false;invalidate();}
        }
        return true;
    }
    private void setZoom(float value,float x,float y){
        float next=Math.max(1,Math.min(7,value));
        float dx=x-getWidth()/2f,dy=y-getHeight()/2f;
        panX=dx-(dx-panX)*next/zoom;
        panY=dy-(dy-panY)*next/zoom;
        zoom=next;invalidate();
    }
    void show(Bitmap src,Bitmap processed,int strength){
        if(source!=src){zoom=1;panX=panY=0;comparing=false;}
        source=src;graded=processed;amount=strength;invalidate();
    }
    void amount(int value){amount=value;invalidate();}
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
        super.onSizeChanged(w,h,oldW,oldH);
        if(source==null||zoom<=1||Math.min(Math.min(w,h),Math.min(oldW,oldH))<=0)return;
        // Keep the same point of the image in the center when the preview changes shape.
        float before=Math.min((float)oldW/source.getWidth(),(float)oldH/source.getHeight());
        float after=Math.min((float)w/source.getWidth(),(float)h/source.getHeight());
        panX*=after/before;panY*=after/before;
    }
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);
        if(source==null)return;
        int w=getWidth(),h=getHeight();
        float factor=Math.min((float)w/source.getWidth(),(float)h/source.getHeight())*zoom;
        float dw=source.getWidth()*factor,dh=source.getHeight()*factor;
        float mx=Math.max(0,(dw-w)/2),my=Math.max(0,(dh-h)/2);
        panX=Math.max(-mx,Math.min(mx,panX));panY=Math.max(-my,Math.min(my,panY));
        dest.set((w-dw)/2+panX,(h-dh)/2+panY,(w+dw)/2+panX,(h+dh)/2+panY);
        paint.setAlpha(255);
        c.drawBitmap(source,null,dest,paint);
        if(!comparing&&graded!=null&&graded!=source&&amount>0){
            paint.setAlpha((amount*255+50)/100);
            c.drawBitmap(graded,null,dest,paint);
        }
        if(comparing||zoom>1.01f){
            float d=getResources().getDisplayMetrics().density;
            paint.setColor(0xcd16171a);
            c.drawRoundRect(12*d,12*d,72*d,40*d,14*d,14*d,paint);
            paint.setColor(Color.WHITE);paint.setTextSize(13*d);paint.setTextAlign(Paint.Align.CENTER);
            c.drawText(comparing?"原图":Math.round(zoom*10)/10f+"×",42*d,31*d,paint);
        }
    }
}
