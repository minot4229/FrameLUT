package studio.framelut;

import android.animation.ValueAnimator;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;
import static studio.framelut.Panel.*;

/** The photo owns the full preview. Camera readouts stay outside the fading tools. */
final class PreviewOverlay {
    private final MainActivity a;
    private final FrameLayout layer;
    private final LinearLayout rail,railTools,actions,extras,dock,looks,meter,readout;
    private final View divider;
    private final PanelHandle railGrip,actionGrip,extraGrip,dockGrip;
    private final ScrollView strip;
    private final HorizontalScrollView timeline;
    private final TextView follow,link,ftp,save,share,rotate,compare,bubbles,keep,assist,library,level,usb,badge,parameters,status;
    private final ValueAnimator fade=new ValueAnimator();
    private float shown=1f;
    private String exposure="",cameraState="";
    private boolean wide,attached,canSave,parametersFolded,statusFolded;

    PreviewOverlay(MainActivity activity){
        a=activity;
        layer=new FrameLayout(a);
        // Leave loading/error feedback above the menus. Empty space passes touches to the photo.
        a.viewBox.addView(layer,2,new FrameLayout.LayoutParams(MATCH,MATCH));
        rail=panel();
        railTools=a.add(rail,a.group(true),MATCH,WRAP,0);
        follow=a.add(railTools,a.label("",12,OK,true),MATCH,38,0);
        follow.setGravity(Gravity.CENTER);
        a.action(follow,"跟随最新",a::toggleFollow);
        TextView photos=a.add(railTools,a.label("照片库",12,TEXT,true),MATCH,36,0);
        photos.setGravity(Gravity.CENTER);
        a.action(photos,"照片库",()->a.openLibrary(true));
        strip=a.add(rail,new ScrollView(a),MATCH,0,1);
        strip.setVerticalScrollBarEnabled(false);
        strip.setOverScrollMode(View.OVER_SCROLL_NEVER);
        timeline=a.add(rail,new HorizontalScrollView(a),0,MATCH,1);
        timeline.setHorizontalScrollBarEnabled(false);
        timeline.setOverScrollMode(View.OVER_SCROLL_NEVER);

        actions=panel();
        rotate=tool("横屏",R.drawable.rotate,TEXT,a::toggleOrientation);
        rotate.setOnLongClickListener(v->{a.followSensor();return true;});
        link=tool("相机",R.drawable.wide_camera,TEXT,()->{
            if(wide&&ReceiverService.active&&!a.direct.active())a.connectionPanel();else a.direct.open();
        });
        ftp=tool("FTP",R.drawable.ftp_receive,TEXT,a::connectionPanel);
        usb=tool("USB",R.drawable.cable,TEXT,a.monitor::button);
        save=tool("保存",R.drawable.wide_export,ACCENT,()->{
            if(a.monitor.showing())a.monitor.latest();else a.export();
        });
        save.setContentDescription("保存预览");
        share=tool("分享",R.drawable.share,TEXT,()->PhotoShare.current(a));
        share.setContentDescription("分享调色照片");
        tool("更多",R.drawable.wide_more,TEXT,this::more);
        // Use the unoccupied fourth edge. It shares the overlay's gestures and fade.
        extras=panel();
        extra("工具",R.drawable.tools,ACCENT,this::tools);
        compare=extra("试色",R.drawable.view_grid,TEXT,this::compare);
        bubbles=extra("气泡",R.drawable.bubbles,TEXT,()->a.openBubbles(false));
        bubbles.setContentDescription("气泡试色");
        bubbles.setTooltipText("场景推荐，长按随机试色");
        bubbles.setOnLongClickListener(v->{a.openBubbles(true);return true;});
        keep=extra("保留",R.drawable.keep,TEXT,()->PhotoPicks.keepCurrent(a));
        keep.setOnLongClickListener(v->{PhotoPicks.show(a);return true;});
        assist=extra("辅助",R.drawable.scope,TEXT,a.monitor::openTools);
        assist.setContentDescription("监看辅助");
        badge=a.label("",12,OK,true);
        badge.setGravity(Gravity.CENTER);a.ellipsis(badge);a.pad(badge,10,0);
        badge.setBackground(a.box(0xdd16191c,16,0));
        a.action(badge,"监看状态",a.monitor::open);
        layer.addView(badge);
        parameters=readout("参数",()->{parametersFolded=!parametersFolded;readouts(exposure,cameraState);});
        status=readout("状态",()->{statusFolded=!statusFolded;readouts(exposure,cameraState);});

        dock=panel();
        a.pad(dock,6,0);
        looks=a.add(dock,a.group(false),MATCH,72,0);
        library=a.add(looks,a.label("LUT 库",12,ACCENT,true),60,50,0);
        library.setGravity(Gravity.CENTER);
        a.action(library,"LUT 库",()->a.openLibrary(false));
        looks.addView(a.scroller,new LinearLayout.LayoutParams(0,MATCH,1));
        divider=a.add(dock,new View(a),1,38,0);
        divider.setBackgroundColor(0x30ffffff);
        meter=a.add(dock,a.group(true),215,MATCH,0);
        readout=a.add(meter,a.group(false),MATCH,24,0);
        level=a.add(readout,a.label("强度",12,0xffc6c9cc,true),0,MATCH,1);
        readout.addView(a.strengthValue,new LinearLayout.LayoutParams(a.dp(50),MATCH));
        railGrip=handle(rail,rail,"photos","照片栏");
        actionGrip=handle(actions,actions,"actions","操作栏");
        extraGrip=handle(extras,extras,"extras","工具栏");
        dockGrip=handle(looks,dock,"looks","LUT 栏");
        layer.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->drawFraction(shown));
        fade.setInterpolator(new PathInterpolator(.2f,0,.15f,1));
        fade.addUpdateListener(v->drawFraction((float)v.getAnimatedValue()));
    }

    private PanelHandle handle(LinearLayout parent,View panel,String id,String name){
        PanelHandle grip=new PanelHandle(a,panel,id,name,()->drawFraction(shown));
        parent.addView(grip,0,new LinearLayout.LayoutParams(a.dp(28),MATCH));
        return grip;
    }
    void resetPanels(){
        android.content.SharedPreferences.Editor edit=a.prefs.edit();
        for(PanelHandle grip:new PanelHandle[]{railGrip,actionGrip,extraGrip,dockGrip})grip.reset(edit);
        edit.apply();
        a.immersed=false;setVisible(true,false);
        a.toast("已恢复横竖屏菜单栏位置并取消固定");
    }

    private TextView readout(String name,Runnable toggle){
        TextView t=a.label("",12,TEXT,true);
        t.setGravity(Gravity.CENTER);a.pad(t,10,8);
        t.setLineSpacing(a.dp(5),1);
        t.setMaxWidth(a.dp(112));
        t.setMinHeight(a.dp(36));
        t.setBackground(a.box(0xcf101215,13,0));
        a.action(t,name,toggle);
        t.setOnLongClickListener(v->{a.monitor.showCameraInfo();return true;});
        // Siblings of the toolbar layer remain touchable after it becomes INVISIBLE.
        t.setVisibility(View.GONE);
        a.viewBox.addView(t,a.viewBox.indexOfChild(a.status),new FrameLayout.LayoutParams(WRAP,WRAP));
        return t;
    }
    private void updateReadout(TextView t,String name,String value,boolean folded){
        if(value.isEmpty()){t.setVisibility(View.GONE);return;}
        showReadout(t,folded);
        String text=folded?name:value;
        if(text.contentEquals(t.getText()))return;
        t.setContentDescription(folded?"展开"+name:text+"，轻点收起，长按查看机身信息");
        t.setTextColor(folded?ACCENT:TEXT);
        int lut=text.indexOf("LUT  ");
        if(t==status&&lut>=0){
            android.text.SpannableString styled=new android.text.SpannableString(text);
            styled.setSpan(new android.text.style.ForegroundColorSpan(ACCENT),lut,text.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            t.setText(styled);
        }else t.setText(text);
    }
    // Only the restore buttons belong to the menus. With both readouts folded
    // and tools hidden, the preview has no chips covering the image.
    private void showReadout(TextView t,boolean folded){
        t.setAlpha(folded?shown:1f);
        t.setVisibility(folded&&shown==0f?View.INVISIBLE:View.VISIBLE);
    }
    private void positionReadouts(){
        float edge=1f-shown;
        float y=-shown*a.dp(wide?36:76);
        parameters.setTranslationX(wide&&!railGrip.isSelected()?-edge*a.dp(82):0f);
        parameters.setTranslationY(y);
        status.setTranslationX(wide&&!actionGrip.isSelected()?edge*a.dp(68):0f);
        status.setTranslationY(y);
        if(parameters.getVisibility()!=View.GONE)showReadout(parameters,parametersFolded);
        if(status.getVisibility()!=View.GONE)showReadout(status,statusFolded);
    }
    private LinearLayout panel(){
        LinearLayout p=a.group(true);
        GradientDrawable surface=a.box(0xe018191c,19,0);
        surface.setStroke(a.dp(1),0x27ffffff);
        p.setBackground(surface);p.setElevation(a.dp(4));
        p.setClickable(true);
        layer.addView(p);
        return p;
    }
    private void position(LinearLayout panel,int gravity,int w,int h,int left,int top,int right,int bottom){
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(w>0?a.dp(w):w,h>0?a.dp(h):h,gravity);
        lp.setMargins(a.dp(left),a.dp(top),a.dp(right),a.dp(bottom));
        panel.setLayoutParams(lp);
    }
    private void size(View view,int w,int h,float weight){
        view.setLayoutParams(new LinearLayout.LayoutParams(w>0?a.dp(w):w,h>0?a.dp(h):h,weight));
    }
    private TextView tool(String title,int icon,int tint,Runnable action){
        TextView t=a.add(actions,a.label(title,11,tint,true),MATCH,0,1);
        t.setGravity(Gravity.CENTER);t.setSingleLine(true);
        t.setCompoundDrawablesWithIntrinsicBounds(0,icon,0,0);
        t.setCompoundDrawablePadding(a.dp(3));
        a.action(t,title,action);return t;
    }
    private TextView extra(String title,int icon,int color,Runnable fn){
        TextView b=a.add(extras,a.label(title,11,color,true),MATCH,0,1);
        b.setGravity(Gravity.CENTER);b.setSingleLine(true);
        b.setCompoundDrawablesWithIntrinsicBounds(0,icon,0,0);
        b.setCompoundDrawablePadding(a.dp(2));a.action(b,title,fn);return b;
    }
    private void tools(){
        Panel.Sheet sheet=a.new Sheet("工具");
        boolean photo=a.original!=null&&!a.monitor.showing();
        if(photo){
            entry(sheet,"气泡试色   ·   场景推荐",()->a.openBubbles(false));
            entry(sheet,"随机 LUT",()->a.openBubbles(true));
            entry(sheet,"LUT 试色   ·   九宫格与 A/B 对比",this::compare);
            entry(sheet,"保留照片和调色",()->PhotoPicks.keepCurrent(a));
            entry(sheet,"按接收尺寸导出 JPEG",()->PhotoPicks.exportCurrent(a));
        }else if(!a.monitor.showing())entry(sheet,"打开照片试色",()->a.pick(MainActivity.PICK_PHOTO));
        entry(sheet,"监看辅助",a.monitor::openTools);
        entry(sheet,"已保留的照片",()->PhotoPicks.show(a));
        entry(sheet,"恢复菜单栏布局",this::resetPanels);
        entry(sheet,"导入 LUT 或 ZIP 色表包",()->a.pick(MainActivity.PICK_LUT));
        entry(sheet,"重新添加「中式公园 · 早八」10 款",a::restoreParkPack);
        sheet.note("保留的照片和调色存放在本机，清空预览缓存不会移除。");
        sheet.show();
    }
    private void compare(){
        if(a.original==null||a.monitor.showing()){a.toast("请先打开或回看一张照片");return;}
        if(a.waiting||a.loadingCatalogue||a.requestedLook!=null){a.toast("请等照片和色表载入完成");return;}
        if(a.comparison==null){
            // Continue receiving, but keep this shot selected while comparing.
            if(a.automatic)a.toggleFollow();
            a.comparison=new LookCompare(a);
            a.comparison.show();
        }
    }
    private void more(){
        Panel.Sheet sheet=a.new Sheet("更多");
        if(a.monitor.showing())sheet.note(a.monitor.caption());else sheet.note(a.photoLabel);
        entry(sheet,"工具",this::tools);
        entry(sheet,"恢复菜单栏布局",this::resetPanels);
        entry(sheet,"USB 监看",a.monitor::open);
        if(a.current!=null)sheet.note(a.chosen==Look.ORIGINAL?"原图":a.chosen.name+"    ·    强度 "+a.amount+"%");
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
    void updateActions(boolean enabled){
        canSave=enabled;
        boolean direct=a.direct.active(),receiving=ReceiverService.active;
        boolean combined=wide&&receiving&&!direct;
        boolean compact=wide||a.getResources().getConfiguration().screenWidthDp<414;
        link.setText(direct?(a.direct.ready()?"直连 "+a.direct.count:"连接中"):combined?"FTP":compact?"相机":"相机直连");
        link.setTextColor(a.direct.ready()||combined?OK:TEXT);
        link.setContentDescription(combined?"FTP 接收":"相机直连");
        ftp.setText(receiving?"FTP "+ReceiverService.received.get():"FTP");
        ftp.setTextColor(receiving?OK:TEXT);
        ftp.setContentDescription(receiving?"FTP 接收中":"FTP 接收");
        boolean watching=a.monitor.showing();
        usb.setText(a.monitor.active()&&!watching?"监看":"USB");
        usb.setContentDescription(a.monitor.active()&&!watching?"返回实时监看":"USB 监看");
        usb.setTextColor(a.monitor.active()?OK:TEXT);
        save.setText(watching?"回看":"保存");
        save.setContentDescription(watching?"回看最新照片":"保存预览");
        boolean clickable=watching?!a.recentViews.isEmpty():enabled;
        save.setEnabled(clickable);save.setAlpha(clickable?1f:.45f);
        boolean photo=a.original!=null&&!watching;
        share.setVisibility(photo?View.VISIBLE:View.GONE);
        share.setEnabled(enabled);share.setAlpha(enabled?1f:.45f);
        if((compare.getVisibility()==View.VISIBLE)!=photo){
            compare.setVisibility(photo?View.VISIBLE:View.GONE);
            bubbles.setVisibility(photo?View.VISIBLE:View.GONE);
            keep.setVisibility(photo?View.VISIBLE:View.GONE);
            if(attached)arrangePanels();
        }
        keep.setEnabled(enabled);keep.setAlpha(enabled?1f:.45f);
        monitorChanged();
        follow.setText(a.automatic?"● 跟随":"↑ 最新");
        follow.setTextColor(a.automatic?OK:ACCENT);
        follow.setContentDescription(a.automatic?"跟随最新":"回到最新");
    }
    void readouts(String bar,String side){
        exposure=bar;cameraState=side;
        updateReadout(parameters,"参数",bar,parametersFolded);
        updateReadout(status,"状态",side,statusFolded);
    }
    void monitorChanged(){
        readouts(a.monitor.cameraBar(),a.monitor.cameraSide());
        badge.setVisibility(!a.monitor.showing()?View.GONE:shown==0f?View.INVISIBLE:View.VISIBLE);
        if(a.monitor.showing()){
            String text=a.monitor.caption();
            if(!text.contentEquals(badge.getText())){badge.setText(text);badge.setContentDescription(text);}
        }
    }
    private static void detach(View v){
        ViewGroup p=(ViewGroup)v.getParent();
        if(p!=null)p.removeView(v);
    }

    // Keep the slider, swatches and photo thumbnails alive while changing their layout.
    void attach(boolean landscape){
        if(!attached||landscape!=wide){
            wide=landscape;attached=true;
            fade.cancel();
            for(PanelHandle grip:new PanelHandle[]{railGrip,actionGrip,extraGrip,dockGrip})grip.orientation(wide);
            detach(a.recent);
            if(wide)strip.addView(a.recent,new ScrollView.LayoutParams(MATCH,WRAP));
            else timeline.addView(a.recent,new HorizontalScrollView.LayoutParams(WRAP,MATCH));
            strip.setVisibility(wide?View.VISIBLE:View.GONE);
            timeline.setVisibility(wide?View.GONE:View.VISIBLE);
            a.recent.setOrientation(wide?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
            a.recent.setGravity(wide?Gravity.CENTER_HORIZONTAL:Gravity.CENTER_VERTICAL);
            a.pad(a.recent,wide?0:2,0);
            detach(a.slider);
            if(wide)meter.addView(a.slider,new LinearLayout.LayoutParams(MATCH,a.dp(42)));
            else readout.addView(a.slider,1,new LinearLayout.LayoutParams(0,MATCH,1));
            // Landscape keeps the library action after the swatches. Portrait aligns it
            // with the photo library button in the floating row directly above.
            detach(library);
            looks.addView(library,wide?2:1,new LinearLayout.LayoutParams(a.dp(60),a.dp(50)));
            rotate.setText(wide?"竖屏":"横屏");
            rotate.setContentDescription("切换到"+rotate.getText()+"，长按跟随手机传感器");
            ftp.setVisibility(wide?View.GONE:View.VISIBLE);
            updateActions(canSave);
            drawFraction(a.immersed?0f:1f);
        }
        arrangePanels();
        layoutHistory();layoutLooks();a.markLooks();
    }
    private void arrangePanels(){
        int width=a.getResources().getConfiguration().screenWidthDp;
        int height=a.getResources().getConfiguration().screenHeightDp;
        actions.setOrientation(wide?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER);
        a.pad(actions,wide?0:4,3);
        rail.setOrientation(wide?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        rail.setGravity(Gravity.CENTER);
        dock.setOrientation(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        dock.setGravity(Gravity.CENTER);
        int room=Math.max(0,height-106);
        int count=compare.getVisibility()==View.VISIBLE?5:2;
        extras.setOrientation(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        a.pad(extras,wide?5:2,wide?3:5);
        size(extraGrip,wide?28:MATCH,wide?MATCH:28,0);
        size(actionGrip,wide?MATCH:28,wide?28:MATCH,0);
        size(railGrip,wide?MATCH:28,wide?28:MATCH,0);
        for(int i=1;i<extras.getChildCount();i++)
            size(extras.getChildAt(i),wide?0:MATCH,wide?MATCH:0,1);
        // Above the status readouts in portrait, opposite the LUT dock in landscape.
        int extraHeight=Math.min(54*count+38,Math.max(0,height-300));
        if(wide)position(extras,Gravity.TOP|Gravity.CENTER_HORIZONTAL,56*count+38,54,0,12,0,0);
        else position(extras,Gravity.TOP|Gravity.END,54,extraHeight,0,82,12,0);
        extras.setVisibility((wide?width<Math.max(468,56*count+220):extraHeight<40*count+38)?View.GONE:View.VISIBLE);
        FrameLayout.LayoutParams chip=new FrameLayout.LayoutParams(WRAP,a.dp(32),Gravity.TOP|Gravity.CENTER_HORIZONTAL);
        chip.topMargin=a.dp(wide?18:80);
        if(wide&&width>=468){
            chip.gravity=Gravity.TOP|Gravity.START;
            chip.leftMargin=a.dp(94);
        }else if(!wide)chip.rightMargin=a.dp(58);
        badge.setMaxWidth(a.dp(wide&&width>=468?Math.max(80,(width-56*count-38)/2-104):Math.max(100,width-104)));
        badge.setLayoutParams(chip);
        FrameLayout.LayoutParams meta=new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.LEFT|Gravity.CENTER_VERTICAL);
        meta.leftMargin=a.dp(wide?94:12);parameters.setLayoutParams(meta);
        FrameLayout.LayoutParams sidePanel=new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.RIGHT|Gravity.CENTER_VERTICAL);
        sidePanel.rightMargin=a.dp(wide?80:12);
        status.setLayoutParams(sidePanel);
        positionReadouts();
        if(wide){
            position(actions,Gravity.END|Gravity.TOP,60,Math.min(room,share.getVisibility()==View.VISIBLE?330:286),0,12,12,94);
            position(rail,Gravity.START|Gravity.TOP,74,MATCH,12,12,0,94);
            position(dock,Gravity.START|Gravity.BOTTOM,MATCH,74,12,0,12,10);
        }else{
            position(actions,Gravity.TOP|Gravity.CENTER_HORIZONTAL,MATCH,58,12,12,12,0);
            position(rail,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL,MATCH,68,12,0,12,134);
            position(dock,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL,MATCH,116,12,0,12,10);
        }
        FrameLayout.LayoutParams info=(FrameLayout.LayoutParams)a.status.getLayoutParams();
        info.bottomMargin=a.dp(wide?99:211);a.status.setLayoutParams(info);
        for(int i=1;i<actions.getChildCount();i++){
            TextView v=(TextView)actions.getChildAt(i);
            size(v,wide?MATCH:0,wide?0:MATCH,1);
            int cell=(room-34)/(share.getVisibility()==View.VISIBLE?6:5);
            int side=wide?a.dp(cell<31?0:Math.min(21,cell-18)):a.dp(21);
            android.graphics.drawable.Drawable glyph=v.getCompoundDrawables()[1];
            if(glyph!=null&&glyph.getBounds().width()!=side){
                glyph.setBounds(0,0,side,side);
                v.setCompoundDrawables(null,glyph,null,null);
            }
        }
        rail.setPadding(0,0,wide?0:a.dp(6),wide?a.dp(6):0);
        size(railTools,wide?MATCH:66,wide?76:MATCH,0);
        size(follow,MATCH,0,1);
        size(railTools.getChildAt(1),MATCH,0,1);
        size(looks,wide?0:MATCH,wide?MATCH:71,wide?1:0);
        size(divider,wide?1:MATCH,wide?38:1,0);
        size(meter,wide?Math.min(244,Math.max(155,Math.round(width*.31f))):MATCH,wide?MATCH:44,0);
        meter.setPadding(a.dp(wide?13:5),wide?a.dp(5):0,a.dp(9),0);
        size(readout,MATCH,wide?24:MATCH,0);
        a.pad(readout,wide?6:0,0);
        size(level,wide?0:50,MATCH,wide?1:0);
        level.setGravity(wide?Gravity.START|Gravity.CENTER_VERTICAL:Gravity.CENTER);
        drawFraction(shown);
    }

    void layoutHistory(){
        rail.setVisibility(wide||!a.recentViews.isEmpty()?View.VISIBLE:View.GONE);
        drawFraction(shown);
        for(ImageView thumb:a.recentViews.values()){
            View frame=(View)thumb.getParent();
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(a.dp(wide?62:56),a.dp(wide?48:54));
            if(wide)p.bottomMargin=a.dp(5);else p.rightMargin=a.dp(5);
            frame.setLayoutParams(p);
        }
        revealSelection();
    }
    void revealSelection(){
        View scroll=wide?strip:timeline;
        scroll.post(()->{
            if((wide?strip:timeline)!=scroll||a.closed)return;
            if(a.automatic){scroll.scrollTo(0,0);return;}
            if(a.current==null)return;
            ImageView item=a.recentViews.get(a.current.getName());
            if(item==null)return;
            View frame=(View)item.getParent();
            if(wide){
                if(frame.getTop()<strip.getScrollY()||frame.getBottom()>strip.getScrollY()+strip.getHeight())
                    strip.scrollTo(0,Math.max(0,frame.getTop()-(strip.getHeight()-frame.getHeight())/2));
            }else if(frame.getLeft()<scroll.getScrollX()||frame.getRight()>scroll.getScrollX()+scroll.getWidth())
                scroll.scrollTo(Math.max(0,frame.getLeft()-(scroll.getWidth()-frame.getWidth())/2),0);
        });
    }
    void layoutLooks(){
        int width=a.getResources().getConfiguration().screenWidthDp;
        int tile=wide?66:Math.min(66,Math.max(48,(width-114)/5));
        a.pad(a.lookRow,wide?4:3,wide?5:3);
        for(int i=0;i<a.lookRow.getChildCount();i++){
            View child=a.lookRow.getChildAt(i);
            if(child instanceof Space){size(child,wide?6:3,1,0);continue;}
            LinearLayout item=(LinearLayout)child;
            size(item,tile,64,0);
            size(item.getChildAt(0),MATCH,44,0);
            size(item.getChildAt(1),MATCH,20,0);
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
        boolean any=railGrip.isSelected()||actionGrip.isSelected()||extraGrip.isSelected()||dockGrip.isSelected();
        layer.setVisibility(shown==0f&&!any?View.INVISIBLE:View.VISIBLE);
        layer.setAlpha(any?1f:shown);
        float edge=1f-shown;
        animatePanel(rail,railGrip,any,wide?-34:0,wide?0:26);
        animatePanel(actions,actionGrip,any,wide?30:0,wide?0:-24);
        animatePanel(extras,extraGrip,any,wide?0:30,wide?-24:0);
        animatePanel(dock,dockGrip,any,0,38);
        fadeChild(badge,any?shown:1f);
        badge.setTranslationY(-edge*a.dp(24));
        positionReadouts();
    }
    private void animatePanel(View panel,PanelHandle grip,boolean any,int x,int y){
        float amount=grip.isSelected()?1f:shown;
        fadeChild(panel,any?amount:1f);
        grip.slide((1-amount)*a.dp(x),(1-amount)*a.dp(y));
    }
    private void fadeChild(View panel,float alpha){
        panel.setAlpha(alpha);
        if(panel.getVisibility()!=View.GONE)panel.setVisibility(alpha==0f?View.INVISIBLE:View.VISIBLE);
    }
}
