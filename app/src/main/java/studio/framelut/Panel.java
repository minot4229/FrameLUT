package studio.framelut;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.graphics.drawable.shapes.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.Locale;

class Panel extends Activity {
    static final int BG=0xff111316,PANEL=0xff1b1e22,SOFT=0xff272b31,TEXT=0xfff4f5f7,
        MUTED=0xffa3a9b2,ACCENT=0xffff895a,OK=0xff8fddae,DIM=0xff717983;
    static final int MATCH=-1,WRAP=-2;
    final int dp(float v){return Math.round(getResources().getDisplayMetrics().density*v);}
    GradientDrawable box(int color,float radius,int stroke){
        GradientDrawable b=new GradientDrawable();b.setColor(color);
        b.setCornerRadius(dp(radius));if(stroke!=0)b.setStroke(dp(1.5f),stroke);return b;
    }
    LinearLayout group(boolean vertical){
        LinearLayout l=new LinearLayout(this);
        l.setOrientation(vertical?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        l.setGravity(vertical?Gravity.START:Gravity.CENTER_VERTICAL);
        return l;
    }
    void pad(View v,int x,int y){v.setPadding(dp(x),dp(y),dp(x),dp(y));}
    <T extends View> T add(LinearLayout parent,T view,int w,int h,float weight){
        parent.addView(view,new LinearLayout.LayoutParams(w>0?dp(w):w,h>0?dp(h):h,weight));return view;
    }
    void gap(LinearLayout parent,int size){boolean vert=parent.getOrientation()==LinearLayout.VERTICAL;add(parent,new Space(this),vert?1:size,vert?size:1,0);}
    TextView label(String text,float sp,int color,boolean bold){
        TextView v=new TextView(this);v.setText(text);v.setTextSize(sp);v.setTextColor(color);
        v.setGravity(Gravity.CENTER_VERTICAL);
        if(bold)v.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        v.setIncludeFontPadding(false);
        return v;
    }
    void action(View v,String desc,Runnable callback){
        v.setContentDescription(desc);
        v.setFocusable(true);v.setClickable(true);v.setOnClickListener(x->callback.run());
        v.setForeground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff),null,box(Color.WHITE,10,0)));
    }
    TextView pill(String text,int fg,int bg,Runnable click){
        TextView t=label(text,13,fg,true);
        t.setGravity(Gravity.CENTER);t.setSingleLine(true);
        pad(t,13,0);t.setBackground(box(bg,22,0));action(t,text,click);
        return t;
    }
    void ellipsis(TextView t){t.setSingleLine(true);t.setEllipsize(TextUtils.TruncateAt.END);}
    final class Sheet extends Dialog {
        final LinearLayout body;
        Runnable dismissAction;
        Sheet(String title){
            super(Panel.this,android.R.style.Theme_Material_NoActionBar);
            Window window=getWindow();
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(.65f);
            window.setGravity(Gravity.BOTTOM);
            ScrollView scroll=new ScrollView(Panel.this);
            scroll.setFillViewport(false);scroll.setBackground(box(PANEL,22,0));
            body=group(true);
            body.setPadding(dp(20),dp(16),dp(20),dp(24));
            scroll.addView(body,new ScrollView.LayoutParams(MATCH,WRAP));
            LinearLayout bar=add(body,group(false),MATCH,42,0);
            add(bar,label(title,21,TEXT,true),0,MATCH,1);
            add(bar,pill("完成",TEXT,SOFT,this::dismiss),WRAP,34,0);
            setContentView(scroll);
            setCanceledOnTouchOutside(true);
            setOnDismissListener(d->{if(dismissAction!=null)dismissAction.run();});
        }
        void note(String s){
            TextView v=add(body,label(s,13,MUTED,false),MATCH,WRAP,0);
            v.setLineSpacing(dp(3),1);pad(v,0,5);
        }
        @Override public void show(){
            super.show();getWindow().setLayout(Math.min(dp(550),getResources().getDisplayMetrics().widthPixels),WRAP);
        }
    }
}
