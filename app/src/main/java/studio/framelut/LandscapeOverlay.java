package studio.framelut;

import android.animation.ValueAnimator;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;
import static studio.framelut.Panel.*;

/** The landscape controls live above PhotoView. They never change its dimensions. */
final class LandscapeOverlay {
    private final MainActivity a;
    private final FrameLayout layer;
    private final LinearLayout rail,actions,dock,meter,readout;
    private final ScrollView strip;
    private final TextView follow,link,save;
    private final ValueAnimator fade=new ValueAnimator();
    private float shown=1f;
    boolean active;

    LandscapeOverlay(MainActivity activity){
        a=activity;
        layer=new FrameLayout(a);
        layer.setVisibility(View.GONE);
        // Keep loading feedback and orientation above the floating tools.
        a.viewBox.addView(layer,2,new FrameLayout.LayoutParams(MATCH,MATCH));
        rail=panel(true,Gravity.START|Gravity.TOP,74,MATCH,12,12,0,94);
        follow=a.add(rail,a.label("",12,OK,true),MATCH,40,0);
        follow.setGravity(Gravity.CENTER);
        a.action(follow,"跟随最新",a.follow::performClick);
        TextView photos=a.add(rail,a.label("照片库",12,TEXT,true),MATCH,36,0);
        photos.setGravity(Gravity.CENTER);
        a.action(photos,"照片库",()->a.openLibrary(true));
        strip=a.add(rail,new ScrollView(a),MATCH,0,1);
        strip.setVerticalScrollBarEnabled(false);
        strip.setOverScrollMode(View.OVER_SCROLL_NEVER);
        rail.setPadding(0,0,0,a.dp(6));

        actions=panel(true,Gravity.END|Gravity.TOP,60,MATCH,0,12,12,94);
        actions.setPadding(0,a.dp(3),0,a.dp(3));
        TextView rotate=tool("竖屏",R.drawable.rotate,TEXT,a::toggleOrientation);
        rotate.setContentDescription("切换到竖屏，长按跟随手机传感器");
        rotate.setOnLongClickListener(v->a.rotate.performLongClick());
        link=tool("相机",R.drawable.wide_camera,TEXT,()->{
            if(ReceiverService.active&&!a.direct.active())a.connectionPanel();else a.direct.open();
        });
        save=tool("保存",R.drawable.wide_export,ACCENT,a.save::performClick);
        save.setContentDescription("保存预览");
        tool("更多",R.drawable.wide_more,TEXT,this::more);

        dock=panel(false,Gravity.START|Gravity.BOTTOM,MATCH,74,12,0,12,10);
        a.pad(dock,6,0);
        TextView plus=a.add(dock,a.label("LUT 库",12,ACCENT,true),60,50,0);
        plus.setGravity(Gravity.CENTER);
        a.action(plus,"LUT 库",()->a.openLibrary(false));
        View line=a.add(dock,new View(a),1,38,0);
        line.setBackgroundColor(0x36ffffff);
        meter=a.add(dock,a.group(true),215,MATCH,0);
        meter.setPadding(a.dp(13),a.dp(5),a.dp(9),0);
        readout=a.add(meter,a.group(false),MATCH,24,0);
        a.pad(readout,6,0);
        a.add(readout,a.label("强度",12,0xffc6c9cc,true),0,MATCH,1);
        fade.setInterpolator(new PathInterpolator(.2f,0,.15f,1));
        fade.addUpdateListener(v->drawFraction((float)v.getAnimatedValue()));
    }

    private LinearLayout panel(boolean vertical,int gravity,int w,int h,int left,int top,int right,int bottom){
        LinearLayout p=a.group(vertical);
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(w>0?a.dp(w):w,h>0?a.dp(h):h,gravity);
        lp.setMargins(a.dp(left),a.dp(top),a.dp(right),a.dp(bottom));
        GradientDrawable surface=a.box(0xe018191c,19,0);
        surface.setStroke(a.dp(1),0x27ffffff);
        p.setBackground(surface);p.setElevation(a.dp(4));
        p.setClickable(true);
        layer.addView(p,lp);
        return p;
    }
    private TextView tool(String title,int icon,int tint,Runnable action){
        TextView t=a.add(actions,a.label(title,11,tint,true),MATCH,0,1);
        t.setGravity(Gravity.CENTER);t.setSingleLine(true);
        t.setCompoundDrawablesWithIntrinsicBounds(0,icon,0,0);
        t.setCompoundDrawablePadding(a.dp(3));
        a.action(t,title,action);return t;
    }
    private void more(){
        Panel.Sheet sheet=a.new Sheet("更多");
        sheet.note(a.filename.getText().toString());
        entry(sheet,"照片库",()->a.openLibrary(true));
        entry(sheet,"LUT 库",()->a.openLibrary(false));
        entry(sheet,"打开照片",()->a.pick(MainActivity.PICK_PHOTO));
        entry(sheet,"导入 LUT",()->a.pick(MainActivity.PICK_LUT));
        entry(sheet,a.direct.active()?"相机直连 · "+a.direct.state:"相机直连",a.direct::open);
        entry(sheet,ReceiverService.active?"FTP · 收到 "+ReceiverService.received.get()+" 张":"FTP 接收",a::connectionPanel);
        entry(sheet,"使用说明",a::guide);
        sheet.show();
    }
    private void entry(Panel.Sheet sheet,String title,Runnable r){
        a.gap(sheet.body,7);
        a.add(sheet.body,a.pill(title,TEXT,SOFT,()->{sheet.dismiss();r.run();}),MATCH,44,0);
    }
    void updateActions(){
        if(!active)return;
        boolean live=a.direct.active(),ftp=ReceiverService.active;
        link.setText(live?(a.direct.ready()?"直连 "+a.direct.count:"连接中"):ftp?"FTP":"相机");
        link.setTextColor(a.direct.ready()||ftp?OK:TEXT);
        link.setContentDescription(live||!ftp?"相机直连":"FTP 接收");
        save.setEnabled(a.save.isEnabled());save.setAlpha(a.save.getAlpha());
        follow.setText(a.automatic?"● 跟随":"↑ 最新");
        follow.setTextColor(a.automatic?OK:ACCENT);
        follow.setContentDescription(a.follow.getContentDescription());
    }
    private static void detach(View v){
        ViewGroup p=(ViewGroup)v.getParent();
        if(p!=null)p.removeView(v);
    }

    // Move the original controls, including their listeners and cached thumbnails.
    void attach(boolean wide){
        if(wide)sizePanels();
        if(wide==active)return;
        active=wide;
        fade.cancel();
        detach(a.recent);detach(a.scroller);detach(a.slider);detach(a.strengthValue);
        a.recent.setOrientation(wide?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        a.recent.setGravity(wide?Gravity.CENTER_HORIZONTAL:Gravity.CENTER_VERTICAL);
        a.pad(a.recent,wide?0:14,wide?0:2);
        if(wide){
            strip.addView(a.recent,new ScrollView.LayoutParams(MATCH,WRAP));
            dock.addView(a.scroller,0,new LinearLayout.LayoutParams(0,MATCH,1));
            meter.addView(a.slider,new LinearLayout.LayoutParams(MATCH,a.dp(42)));
            readout.addView(a.strengthValue,new LinearLayout.LayoutParams(a.dp(54),MATCH));
        }else{
            a.timeline.addView(a.recent,new HorizontalScrollView.LayoutParams(WRAP,MATCH));
            a.editing.addView(a.scroller,1,new LinearLayout.LayoutParams(MATCH,a.dp(81)));
            a.mix.addView(a.slider,new LinearLayout.LayoutParams(0,MATCH,1));
            a.mix.addView(a.strengthValue,new LinearLayout.LayoutParams(a.dp(46),MATCH));
        }
        a.strengthValue.setTextColor(wide?ACCENT:TEXT);
        FrameLayout.LayoutParams info=(FrameLayout.LayoutParams)a.status.getLayoutParams();
        info.bottomMargin=a.dp(wide?99:12);a.status.setLayoutParams(info);
        layoutHistory();layoutLooks();a.markLooks();updateActions();
        setVisible(wide&&!a.immersed,false);
    }

    private void sizePanels(){
        int width=a.getResources().getConfiguration().screenWidthDp;
        int height=a.getResources().getConfiguration().screenHeightDp;
        int mw=a.dp(Math.min(244,Math.max(155,width*.31f)));
        if(meter.getLayoutParams().width!=mw){
            meter.getLayoutParams().width=mw;meter.requestLayout();
        }
        int room=Math.max(0,height-106);
        FrameLayout.LayoutParams layout=(FrameLayout.LayoutParams)actions.getLayoutParams();
        int h=room<258?MATCH:a.dp(258);
        if(layout.height!=h){layout.height=h;actions.requestLayout();}
        for(int i=0;i<actions.getChildCount();i++){
            TextView v=(TextView)actions.getChildAt(i);
            int icon=room<166?0:a.dp(21);
            android.graphics.drawable.Drawable glyph=v.getCompoundDrawables()[1];
            if(glyph!=null&&glyph.getBounds().width()!=icon){
                glyph.setBounds(0,0,icon,icon);
                v.setCompoundDrawables(null,glyph,null,null);
            }
        }
    }

    void layoutHistory(){
        for(ImageView thumb:a.recentViews.values()){
            View frame=(View)thumb.getParent();
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(a.dp(active?62:54),a.dp(active?48:54));
            if(active)p.bottomMargin=a.dp(5);else p.rightMargin=a.dp(6);
            frame.setLayoutParams(p);
        }
        revealSelection();
    }
    void revealSelection(){
        View scroll=active?strip:a.timeline;
        scroll.post(()->{
            if((active?strip:a.timeline)!=scroll||a.closed)return;
            if(a.automatic){scroll.scrollTo(0,0);return;}
            if(a.current==null)return;
            ImageView item=a.recentViews.get(a.current.getName());
            if(item==null)return;
            View frame=(View)item.getParent();
            if(active){
                if(frame.getTop()<strip.getScrollY()||frame.getBottom()>strip.getScrollY()+strip.getHeight())
                    strip.scrollTo(0,Math.max(0,frame.getTop()-(strip.getHeight()-frame.getHeight())/2));
            }else if(frame.getLeft()<scroll.getScrollX()||frame.getRight()>scroll.getScrollX()+scroll.getWidth())
                scroll.scrollTo(Math.max(0,frame.getLeft()-(scroll.getWidth()-frame.getWidth())/2),0);
        });
    }
    void layoutLooks(){
        a.pad(a.lookRow,active?4:12,active?5:0);
        for(View v:a.lookItems.values()){
            LinearLayout item=(LinearLayout)v;
            item.setLayoutParams(new LinearLayout.LayoutParams(a.dp(66),a.dp(active?64:78)));
            item.getChildAt(0).setLayoutParams(new LinearLayout.LayoutParams(MATCH,a.dp(active?44:54)));
            item.getChildAt(1).setLayoutParams(new LinearLayout.LayoutParams(MATCH,a.dp(active?20:23)));
        }
    }
    void drag(float distance){
        fade.cancel();
        float progress=Math.min(1f,distance/a.dp(38));
        drawFraction(a.immersed?progress:1f-progress);
    }
    void setVisible(boolean visible,boolean animate){
        fade.cancel();
        float target=visible?1f:0f;
        if(!animate||shown==target){drawFraction(target);return;}
        fade.setFloatValues(shown,target);
        // Finish just the remaining travel after a finger drag.
        fade.setDuration(Math.max(32,Math.round(Math.abs(target-shown)*115)));
        fade.start();
    }
    private void drawFraction(float fraction){
        shown=fraction;
        layer.setVisibility(shown==0f?(active?View.INVISIBLE:View.GONE):View.VISIBLE);
        layer.setAlpha(shown);
        float edge=1f-shown;
        rail.setTranslationX(-edge*a.dp(34));
        actions.setTranslationX(edge*a.dp(30));
        dock.setTranslationY(edge*a.dp(38));
    }
}
