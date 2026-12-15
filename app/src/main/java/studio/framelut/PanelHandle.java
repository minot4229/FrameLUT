package studio.framelut;

import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.*;
import android.widget.TextView;

import static studio.framelut.Panel.*;

/** Dedicated four-dot grip. The saved position and the temporary fade offset are independent. */
final class PanelHandle extends TextView {
    private final MainActivity a;
    private final View panel;
    private final String key;
    private final int slop;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable hold=()->lift();
    private String placement;
    private boolean dragging,lifted;
    private float downX,downY,startX,startY,fx=-1,fy=-1,slideX,slideY;

    PanelHandle(MainActivity activity,View target,String id,String name,Runnable changed){
        super(activity);a=activity;panel=target;
        key="preview.panel."+id+".";
        slop=ViewConfiguration.get(a).getScaledTouchSlop();
        setSelected(a.prefs.getBoolean(key+"pin",false));
        setGravity(Gravity.CENTER);
        setContentDescription(name+"手柄");
        setFocusable(true);
        setOnClickListener(v->{
            setSelected(!isSelected());
            a.prefs.edit().putBoolean(key+"pin",isSelected()).apply();
            changed.run();
            a.toast(isSelected()?name+"已固定，收起其他工具时仍显示":name+"已取消固定");
            invalidate();
        });
        panel.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->place());
    }
    void orientation(boolean wide){
        endTouch();
        placement=key+(wide?"wide.":"tall.");
        restore();
    }
    private void restore(){
        fx=a.prefs.getFloat(placement+"x",-1);fy=a.prefs.getFloat(placement+"y",-1);
        place();
    }
    void reset(SharedPreferences.Editor edit){
        for(String suffix:new String[]{"pin","wide.x","wide.y","tall.x","tall.y"})edit.remove(key+suffix);
        fx=fy=-1;setSelected(false);place();invalidate();
    }
    void slide(float x,float y){
        slideX=x;slideY=y;place();
    }
    private float span(boolean horizontal){
        View frame=(View)panel.getParent();
        return Math.max(0,(horizontal?frame.getWidth()-panel.getWidth():frame.getHeight()-panel.getHeight())-2*a.dp(5));
    }
    private void place(){
        if(panel.getParent()==null||panel.getWidth()==0)return;
        float inset=a.dp(5);
        panel.setTranslationX((fx<0?0:inset+fx*span(true)-panel.getLeft())+slideX);
        panel.setTranslationY((fy<0?0:inset+fy*span(false)-panel.getTop())+slideY);
    }
    private void lift(){
        if(lifted||!isPressed())return;
        lifted=true;panel.bringToFront();panel.setElevation(a.dp(12));
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);invalidate();
    }
    private void endTouch(){
        removeCallbacks(hold);setPressed(false);
        if(lifted)panel.setElevation(a.dp(4));
        dragging=lifted=false;invalidate();
    }
    private void move(MotionEvent e){
        float dx=e.getRawX()-downX,dy=e.getRawY()-downY;
        if(!dragging&&dx*dx+dy*dy<=slop*slop)return;
        lift();dragging=true;
        float inset=a.dp(5);
        fx=Math.max(0,Math.min(1,(startX+dx-inset)/Math.max(1,span(true))));
        fy=Math.max(0,Math.min(1,(startY+dy-inset)/Math.max(1,span(false))));
        place();
    }
    @Override public boolean onTouchEvent(MotionEvent e){
        switch(e.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                downX=e.getRawX();downY=e.getRawY();
                startX=panel.getX()-slideX;startY=panel.getY()-slideY;
                setPressed(true);postDelayed(hold,260);invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if(isPressed())move(e);
                return true;
            case MotionEvent.ACTION_UP:
                if(!isPressed())return true;
                move(e);
                boolean tap=!dragging&&!lifted;
                if(dragging)a.prefs.edit().putFloat(placement+"x",fx).putFloat(placement+"y",fy).apply();
                endTouch();
                if(tap)performClick();
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                endTouch();restore();return true;
            default:return true;
        }
    }
    @Override protected void onDetachedFromWindow(){endTouch();super.onDetachedFromWindow();}
    @Override protected void onDraw(Canvas c){
        float x=getWidth()/2f,y=getHeight()/2f;
        float unit=getResources().getDisplayMetrics().density;
        if(isSelected()||isPressed()||isFocused()){
            paint.setColor(isSelected()?0x42ff895a:0x28ffffff);
            c.drawCircle(x,y,12*unit,paint);
        }
        paint.setColor(lifted?TEXT:isSelected()?ACCENT:MUTED);
        float offset=3.5f*unit;
        for(int i=0;i<4;i++)c.drawCircle(x+((i&1)==0?-offset:offset),y+(i<2?-offset:offset),2*unit,paint);
    }
}
