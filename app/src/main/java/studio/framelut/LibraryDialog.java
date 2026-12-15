package studio.framelut;

import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.text.*;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.*;

import static studio.framelut.Panel.*;
import static studio.framelut.LibraryOrder.*;

/** A full-height local library. Sorting never changes the arrival order or quick strip. */
final class LibraryDialog extends Dialog {
    private static final int PAGE_SIZE=60;
    private final MainActivity a;
    final boolean photos;
    private final LibraryData data;
    private final String key;
    private final LinearLayout root,entries,top,filters;
    private final LinearLayout pager;
    private final TextView previous,pageLabel,next;
    private final ScrollView scroll;
    private final TextView count,groupButton,sortButton,direction,star,search;
    private final ImageButton viewMode;
    private final EditText query;
    private final QuickShelf shelf;
    private final Set<String> folded=new HashSet<>();
    private final Map<String,ImageView> thumbnails=new LinkedHashMap<>();
    private final LinkedHashSet<String> selection=new LinkedHashSet<>();
    private final Map<String,TextView> checks=new LinkedHashMap<>();
    private final Map<String,View> cards=new HashMap<>();
    private final android.util.LruCache<String,Bitmap> graded=new android.util.LruCache<>(PhotoStore.MAX_COUNT);
    private LinearLayout picks,selectionBar;
    private TextView selectAll,share;
    private boolean selecting;
    private Map<String,List<Item>> ordered=Collections.emptyMap();
    private int total,page,pages;
    private final SimpleDateFormat shortDate=new SimpleDateFormat("MM/dd HH:mm",Locale.CHINA);
    private final SimpleDateFormat fullDate=new SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.CHINA);
    private Group group;
    private Sort sort;
    private boolean descending,favorites;
    private volatile boolean closed;
    private int columns,tileHeight;
    private boolean wide,grid;
    private volatile int epoch;
    private final Runnable update=this::refreshData;
    private void refreshData(){
        if(!closed){
            if(dragging()){scheduleUpdate();return;}
            if(!photos)shelfRefresh();
            rebuild(false);
        }
    }
    private boolean dragging(){return shelf!=null&&shelf.dragging();}
    private void shelfRefresh(){if(shelf!=null)shelf.refresh();}
    void scheduleUpdate(){a.main.removeCallbacks(update);a.main.postDelayed(update,180);}

    LibraryDialog(MainActivity activity,boolean photoMode){
        super(activity,android.R.style.Theme_Material_NoActionBar);
        a=activity;photos=photoMode;data=a.library;
        key=photos?"album.":"looks.";
        group=Group.valueOf(data.db.getString(key+"group",photos?"DAY":"STYLE"));
        sort=Sort.valueOf(data.db.getString(key+"sort",photos?"ADDED":"USES"));
        descending=data.db.getBoolean(key+"desc",true);
        favorites=data.db.getBoolean(key+"favorites",false);
        grid=data.db.getBoolean(key+"grid",true);
        Window w=getWindow();
        w.setBackgroundDrawable(a.box(BG,0,0));
        w.setStatusBarColor(BG);w.setNavigationBarColor(PANEL);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        root=a.group(true);root.setBackgroundColor(BG);
        top=a.add(root,a.group(false),MATCH,50,0);a.pad(top,12,0);
        a.add(top,a.label(photos?"照片库":"LUT 库",21,TEXT,true),WRAP,MATCH,0);
        a.gap(top,7);
        count=a.add(top,a.label("",12,MUTED,false),0,MATCH,1);a.ellipsis(count);
        viewMode=a.add(top,new ImageButton(a),40,40,0);
        viewMode.setBackground(a.box(SOFT,12,0));
        a.pad(viewMode,9,9);
        a.action(viewMode,"",()->{
            grid=!grid;
            data.db.edit().putBoolean(key+"grid",grid).apply();
            configure(root.getWidth()/a.getResources().getDisplayMetrics().density);
            if(photos)rebuild(true);else renderPage(page,0);
        });
        search=button(top,"搜索",TEXT,46,this::toggleSearch);
        button(top,photos?"打开":"导入",ACCENT,46,()->{
            if(photos){dismiss();a.pick(MainActivity.PICK_PHOTO);}
            else a.pick(MainActivity.PICK_LUT);
        });
        a.gap(top,5);
        TextView done=button(top,"完成",BG,50,this::dismiss);
        done.setBackground(a.box(ACCENT,19,0));
        query=a.add(root,new EditText(a),MATCH,44,0);
        query.setSingleLine(true);query.setHint("搜索名称、风格或来源");
        query.setTextSize(15);query.setTextColor(TEXT);query.setHintTextColor(MUTED);
        query.setBackgroundColor(PANEL);a.pad(query,18,0);
        query.setVisibility(View.GONE);
        query.addTextChangedListener(new TextWatcher(){
            public void afterTextChanged(Editable value){rebuild(true);}
            public void beforeTextChanged(CharSequence s,int i,int c,int n){}
            public void onTextChanged(CharSequence s,int i,int b,int n){}
        });
        filters=a.add(root,a.group(false),MATCH,48,0);a.pad(filters,12,0);
        groupButton=chip(filters,this::chooseGroup);
        a.gap(filters,6);
        sortButton=chip(filters,this::chooseSort);
        a.gap(filters,6);
        direction=button(filters,"↓",TEXT,41,()->{descending=!descending;changeOrder();});
        direction.setBackground(a.box(SOFT,12,0));direction.setTextSize(19);
        a.gap(filters,6);
        star=button(filters,"☆",ACCENT,41,()->{favorites=!favorites;changeOrder();});
        star.setTextSize(19);
        scroll=a.add(root,new ScrollView(a),MATCH,0,1);
        scroll.setVerticalScrollBarEnabled(false);
        entries=a.group(true);a.pad(entries,12,3);
        scroll.addView(entries,new ScrollView.LayoutParams(MATCH,WRAP));
        if(!photos){
            pager=a.add(root,a.group(false),MATCH,43,0);a.pad(pager,12,0);
            previous=button(pager,"上一页",ACCENT,76,()->renderPage(page-1,0));
            pageLabel=button(pager,"",TEXT,0,this::jumpToPage);
            next=button(pager,"下一页",ACCENT,76,()->renderPage(page+1,0));
            shelf=new QuickShelf(a,()->{
                a.fillLookBar();
                root.post(()->{if(!closed)rebuild(false);});
            });
            a.add(root,shelf,MATCH,WRAP,0);
        }else{
            pager=null;previous=pageLabel=next=null;shelf=null;
            picks=a.add(root,a.group(false),MATCH,52,0);a.pad(picks,12,0);
            button(picks,"已保留的照片",TEXT,0,()->PhotoPicks.show(a)).setBackground(a.box(SOFT,12,0));
            a.gap(picks,8);
            button(picks,"多选分享",BG,0,()->selectionMode(true)).setBackground(a.box(ACCENT,12,0));
            selectionBar=a.add(root,a.group(false),MATCH,52,0);a.pad(selectionBar,12,0);
            button(selectionBar,"取消",TEXT,62,()->selectionMode(false));
            selectAll=button(selectionBar,"全选",TEXT,90,this::toggleAll);
            a.gap(selectionBar,8);
            share=button(selectionBar,"分享",BG,0,()->PhotoShare.recent(a,selection));
            share.setBackground(a.box(ACCENT,12,0));
            selectionBar.setVisibility(View.GONE);
        }
        setContentView(root);
        configure(a.getResources().getConfiguration().screenWidthDp);
        root.addOnLayoutChangeListener((v,x,y,r,b,x0,y0,r0,b0)->{
            if(r-x<=0||closed)return;
            float width=(r-x)/a.getResources().getDisplayMetrics().density;
            if(columns!=columnCount(width)||wide!=(width>=650&&a.landscape())||(grid&&tileHeight!=heightFor(width))){
                root.post(()->{if(!closed){configure(width);rebuild(false);}});
            }
        });
        setOnDismissListener(d->{
            closed=true;epoch++;a.main.removeCallbacks(update);
            if(a.manager==this)a.manager=null;
        });
        rebuild(true);
    }
    @Override public void onBackPressed(){
        if(selecting)selectionMode(false);else super.onBackPressed();
    }
    private void selectionMode(boolean on){
        selecting=on;
        if(!on)selection.clear();
        picks.setVisibility(on?View.GONE:View.VISIBLE);
        selectionBar.setVisibility(on?View.VISIBLE:View.GONE);
        rebuild(false);
    }
    private void toggle(String id){
        if(!selection.remove(id))selection.add(id);
        updateSelection();
    }
    private void toggleAll(){
        if(selection.containsAll(checks.keySet()))selection.removeAll(checks.keySet());
        else selection.addAll(checks.keySet());
        updateSelection();
    }
    private void updateSelection(){
        if(!selecting)return;
        List<String> order=new ArrayList<>(selection);
        for(Map.Entry<String,TextView> entry:checks.entrySet()){
            String id=entry.getKey();
            int index=order.indexOf(id);
            TextView check=entry.getValue();
            check.setText(index<0?"○":String.valueOf(index+1));
            check.setTextColor(index<0?TEXT:BG);
            check.setBackground(new android.graphics.drawable.InsetDrawable(
                    a.box(index<0?0xbb101216:ACCENT,14,0),a.dp(4)));
            View card=cards.get(id);
            card.setSelected(index>=0);
            card.setBackground(a.box(PANEL,12,index>=0?ACCENT:0));
        }
        boolean all=!checks.isEmpty()&&selection.containsAll(checks.keySet());
        selectAll.setText(all?"取消全选":"全选");selectAll.setContentDescription(selectAll.getText());
        selectAll.setEnabled(!checks.isEmpty());
        share.setText("分享 "+selection.size()+" 张");share.setContentDescription(share.getText());
        share.setEnabled(!selection.isEmpty());share.setAlpha(selection.isEmpty()?.45f:1f);
    }
    private void photoAction(View card,Item i,File f){
        if(selecting){
            cards.put(i.id,card);
            a.action(card,"选择 "+i.name,()->toggle(i.id));
        }else{
            a.action(card,"回看 "+i.name,()->{dismiss();a.review(f);});
            card.setOnLongClickListener(v->{selection.add(i.id);selectionMode(true);return true;});
        }
    }
    private int columnCount(float width){
        if(grid)return Math.max(2,Math.min(7,(int)(width/116)));
        return Math.max(1,Math.min(3,(int)(width/325)));
    }
    private int heightFor(float width){
        int n=columnCount(width);
        return 30+Math.min(130,Math.max(81,Math.round(.82f*((width-24-8*(n-1))/n))));
    }
    private void configure(float width){
        columns=columnCount(width);
        tileHeight=heightFor(width);
        viewMode.setImageResource(grid?R.drawable.view_list:R.drawable.view_grid);
        String switchTo=grid?"切换到列表视图":"切换到图标视图";
        viewMode.setContentDescription(switchTo);viewMode.setTooltipText(switchTo);
        boolean compact=width>=650&&a.landscape();
        if(compact==wide)return;
        wide=compact;
        ((ViewGroup)filters.getParent()).removeView(filters);
        if(wide)top.addView(filters,3,new LinearLayout.LayoutParams(a.dp(Math.min(394,width-334)),MATCH));
        else root.addView(filters,2,new LinearLayout.LayoutParams(MATCH,a.dp(48)));
        Panel.hideBars(getWindow());
    }
    @Override public void show(){
        Panel.prepareDialog(getWindow());
        super.show();
        getWindow().setLayout(MATCH,MATCH);
        Panel.focusDialog(getWindow());
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(focused)Panel.hideBars(getWindow());
    }
    private TextView button(LinearLayout parent,String text,int color,int width,Runnable fn){
        TextView b=a.add(parent,a.pill(text,color,0,fn),width,37,width==0?1:0);
        a.pad(b,2,0);a.ellipsis(b);return b;
    }
    private TextView chip(LinearLayout row,Runnable fn){
        TextView b=button(row,"",TEXT,0,fn);b.setTextSize(12);
        b.setBackground(a.box(SOFT,12,0));return b;
    }
    private void toggleSearch(){
        boolean opening=query.getVisibility()!=View.VISIBLE;
        InputMethodManager keyboard=a.getSystemService(InputMethodManager.class);
        if(opening){
            query.setVisibility(View.VISIBLE);query.requestFocus();search.setText("收起");
            query.post(()->{if(!closed)keyboard.showSoftInput(query,InputMethodManager.SHOW_IMPLICIT);});
        }else{
            keyboard.hideSoftInputFromWindow(query.getWindowToken(),0);
            query.setText("");query.setVisibility(View.GONE);search.setText("搜索");
        }
        search.setContentDescription(search.getText());
    }
    private void chooseGroup(){
        String[] labels=new String[Group.values().length];
        for(Group g:Group.values())labels[g.ordinal()]=g.label;
        new Panel.Prompt(a).setTitle("分组方式").setSingleChoiceItems(labels,group.ordinal(),(d,index)->{
            group=Group.values()[index];folded.clear();changeOrder();d.dismiss();
        }).show();
    }
    private void chooseSort(){
        String[] labels=new String[Sort.values().length];
        for(Sort s:Sort.values())labels[s.ordinal()]=sortLabel(s);
        new Panel.Prompt(a).setTitle(group==Group.NONE?"排序方式":"组内排序")
            .setSingleChoiceItems(labels,sort.ordinal(),(d,index)->{
                sort=Sort.values()[index];
                descending=sort!=Sort.NAME&&sort!=Sort.STYLE;
                changeOrder();d.dismiss();
            }).show();
    }
    private String sortLabel(Sort s){
        if(photos&&s==Sort.USES)return "查看次数";
        if(photos&&s==Sort.LAST)return "最近查看";
        return s.label;
    }
    private void changeOrder(){
        data.db.edit().putString(key+"group",group.name()).putString(key+"sort",sort.name())
                .putBoolean(key+"desc",descending).putBoolean(key+"favorites",favorites).apply();
        rebuild(true);
    }
    private void filters(){
        groupButton.setText((group==Group.NONE?"不分组":"分组 · "+group.label)+" ▾");
        groupButton.setContentDescription("分组方式 "+group.label);
        String mode=group==Group.NONE?"排序":"组内";
        sortButton.setText(mode+" · "+sortLabel(sort)+" ▾");
        sortButton.setContentDescription((group==Group.NONE?"排序方式 ":"组内排序 ")+sortLabel(sort));
        direction.setText(descending?"↓":"↑");
        direction.setContentDescription(descending?"降序，点按改为升序":"升序，点按改为降序");
        star.setText(favorites?"★":"☆");
        star.setTextColor(favorites?ACCENT:TEXT);
        star.setBackground(a.box(favorites?0xff412e26:SOFT,12,0));
        star.setSelected(favorites);
        star.setContentDescription(favorites?"已筛选收藏，点按查看全部":"仅看收藏");
    }

    private void jumpToPage(){
        EditText input=new EditText(a);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint("请输入 1 至 "+pages+" 的页码");
        input.setText(String.valueOf(page+1));input.selectAll();
        FrameLayout frame=new FrameLayout(a);a.pad(frame,22,6);
        frame.addView(input,new FrameLayout.LayoutParams(MATCH,WRAP));
        AlertDialog dialog=new Panel.Prompt(a).setTitle("跳转到指定页").setView(frame)
            .setNegativeButton("取消",null).setPositiveButton("跳转",null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            int target=0;
            try{target=Integer.parseInt(input.getText().toString());}catch(NumberFormatException ignored){}
            if(target<1||target>pages){input.setError("请输入 1 至 "+pages+" 的页码");return;}
            dialog.dismiss();renderPage(target-1,0);
        });
    }
    private void rebuild(boolean reset){
        if(closed)return;
        filters();
        List<Item> all=data.all(photos);
        if(selecting){
            Set<String> live=new HashSet<>();
            for(Item i:all)live.add(i.id);
            if(selection.retainAll(live))a.toast("已从选择中移除过期照片");
        }
        total=all.size();
        String q=query.getText().toString().trim().toLowerCase(Locale.ROOT);
        all.removeIf(i->(favorites&&!i.favorite)||(!q.isEmpty()&&
                !(i.name+" "+i.style+" "+i.origin).toLowerCase(Locale.ROOT).contains(q)));
        count.setText(all.size()==total?String.valueOf(total):all.size()+" / "+total);
        // Sort the complete filtered catalogue once. Turning pages only rebuilds the visible cards.
        ordered=sections(all,group,sort,descending);
        renderPage(reset?0:page,reset?0:scroll.getScrollY());
    }
    private int slotsBefore(String section){
        int n=0;
        for(Map.Entry<String,List<Item>> part:ordered.entrySet()){
            if(part.getKey().equals(section))break;
            n+=folded.contains(part.getKey())?1:part.getValue().size();
        }
        return n;
    }
    private void renderPage(int requested,int scrollY){
        if(closed)return;
        epoch++;
        if(!photos){
            // A folded group occupies just one slot, even if it used to fill several pages.
            pages=1+Math.max(0,slotsBefore(null)-1)/PAGE_SIZE;
            page=Math.max(0,Math.min(requested,pages-1));
            pager.setVisibility(pages>1?View.VISIBLE:View.GONE);
            previous.setEnabled(page>0);previous.setAlpha(page>0?1f:.35f);
            next.setEnabled(page+1<pages);next.setAlpha(page+1<pages?1f:.35f);
            pageLabel.setText((page+1)+" / "+pages+" 页  ▾");
            pageLabel.setContentDescription("第 "+(page+1)+" 页，共 "+pages+" 页，点按跳转");
        }
        int offset=requested==page?scrollY:0;
        entries.removeAllViews();thumbnails.clear();checks.clear();cards.clear();
        if(ordered.isEmpty()){
            TextView note=a.add(entries,a.label(total==0?(photos?"还没有缓存的照片":"可导入 .cube 或 .zip 色表包"):
                    favorites?"没有匹配的收藏，点星号可取消筛选":"没有匹配的结果",14,MUTED,false),MATCH,94,0);
            note.setGravity(Gravity.CENTER);
        }
        LinearLayout singles=null;
        int packed=0;
        int perRow=grid&&ordered.size()>1?Math.min(columns,ordered.size()):columns;
        int height=grid?tileHeight:wide?66:78;
        int skip=page*PAGE_SIZE,remaining=PAGE_SIZE;
        for(Map.Entry<String,List<Item>> part:ordered.entrySet()){
            String name=part.getKey();
            List<Item> items=part.getValue();
            int groupSize=items.size();
            if(!photos){
                if(remaining==0)break;
                int slots=folded.contains(name)?1:groupSize;
                if(skip>=slots){skip-=slots;continue;}
                int take=Math.min(remaining,slots-skip);
                items=items.subList(skip,skip+take);
                remaining-=take;skip=0;
            }
            // Small groups are common for presets. Share a row instead of leaving
            // half of the landscape list empty under each single-item heading.
            if((grid||wide)&&group!=Group.NONE&&groupSize==1){
                if(singles==null)singles=a.add(entries,a.group(false),MATCH,height+(wide?36:44),0);
                else a.gap(singles,8);
                LinearLayout block=a.add(singles,a.group(true),0,MATCH,1);
                if(!heading(block,name,1)){
                    LinearLayout row=a.add(block,a.group(false),MATCH,height,0);
                    card(row,items.get(0));
                }
                if(++packed==perRow){singles=null;packed=0;}
                continue;
            }
            if(singles!=null){padRow(singles,packed,perRow);singles=null;packed=0;}
            if(group!=Group.NONE){
                if(heading(entries,name,groupSize))continue;
            }
            for(int start=0;start<items.size();start+=columns){
                LinearLayout row=a.add(entries,a.group(false),MATCH,height,0);
                for(int col=0;col<columns;col++){
                    if(col>0)a.gap(row,8);
                    if(start+col>=items.size()){a.add(row,new Space(a),0,MATCH,1);continue;}
                    card(row,items.get(start+col));
                }
                a.gap(entries,7);
            }
        }
        if(singles!=null)padRow(singles,packed,perRow);
        updateSelection();
        a.gap(entries,8);
        int render=epoch;
        scroll.post(()->{if(render==epoch)scroll.scrollTo(0,offset);});
        if(!photos&&a.manager==this)a.updateLookIcons();
    }
    private void padRow(LinearLayout row,int used,int target){
        for(int k=used;k<target;k++){a.gap(row,8);a.add(row,new Space(a),0,MATCH,1);}
    }
    private void card(LinearLayout row,Item item){
        if(grid)iconCard(row,item);
        else if(photos)photoCard(row,item);
        else lookCard(row,item);
    }
    private boolean heading(LinearLayout parent,String name,int amount){
        boolean hidden=folded.contains(name);
        LinearLayout section=a.add(parent,a.group(false),MATCH,wide?31:38,0);a.pad(section,4,0);
        TextView title=a.add(section,a.label(name,14,TEXT,true),0,MATCH,1);a.ellipsis(title);
        a.add(section,a.label(amount+(hidden?"    ＋":"    −"),13,MUTED,false),WRAP,MATCH,0);
        a.action(section,(hidden?"展开 ":"收起 ")+name+" "+amount,()->{
            if(!folded.remove(name))folded.add(name);
            if(photos)rebuild(false);
            else{
                int start=slotsBefore(name)/PAGE_SIZE;
                renderPage(start,start==page?scroll.getScrollY():0);
            }
        });
        return hidden;
    }
    private String details(Item i){
        String stat;
        switch(sort){
            case ADDED:stat=i.added>0?shortDate.format(new Date(i.added)):"时间未知";break;
            case LAST:stat=i.last>0?shortDate.format(new Date(i.last)):photos?"未查看":"未使用";break;
            default:stat=i.uses+" 次";
        }
        return (i.favorite?"★  ":"")+i.style+"  ·  "+stat;
    }
    private void menu(LinearLayout parent,Item i){
        TextView b=a.add(parent,a.label("⋯",21,MUTED,true),40,MATCH,0);
        b.setGravity(Gravity.CENTER);a.action(b,"管理 "+i.name,()->options(i));
    }
    private void loadPhoto(ImageView image,Item i,File f){
        LibraryData.Grade grade=data.grade(f);
        if(grade==null){image.setContentDescription("缺少 LUT");return;}
        boolean raw=grade.look==Look.ORIGINAL||grade.amount==0;
        String key=raw?i.id:i.id+"/"+grade.look.id+"/"+grade.amount;
        android.util.LruCache<String,Bitmap> cache=raw?a.icons:graded;
        Bitmap bitmap=cache.get(key);
        if(bitmap!=null)image.setImageBitmap(bitmap);
        else{
            int render=epoch;
            a.thumbs.execute(()->{
                if(closed||epoch!=render||a.closed)return;
                try{
                      Bitmap loaded=raw?PhotoStore.load(f,288):PhotoStore.graded(f,288,
                              a.lookStore.resolve(grade.look),grade.amount,()->closed||epoch!=render||a.closed);
                      cache.put(key,loaded);
                    a.post(()->{if(!closed&&epoch==render)image.setImageBitmap(loaded);});
                }catch(Exception|OutOfMemoryError ignored){}
            });
        }
    }
    private void loadLook(ImageView image,Look look){
        Bitmap preview=a.swatches.get(look.id);
        image.setImageBitmap(preview==null?a.sample(look):preview);
        thumbnails.put(look.id,image);
    }
    private void photoCard(LinearLayout row,Item i){
        File f=new File(a.dir,i.id);
        LinearLayout card=a.add(row,a.group(false),0,MATCH,1);
        card.setBackground(a.box(PANEL,12,f.equals(a.current)?ACCENT:0));
        a.pad(card,7,0);
        loadPhoto(a.add(card,a.icon(),78,54,0),i,f);
        LinearLayout text=a.add(card,a.group(true),0,54,1);a.pad(text,10,0);
        TextView name=a.add(text,a.label(i.name,14,TEXT,true),MATCH,28,0);a.ellipsis(name);
        LibraryData.Grade grade=data.grade(f);
        String title=grade==null?"缺少 LUT":grade.title();
        TextView summary=a.add(text,a.label(title+"  ·  "+details(i),11,i.favorite?ACCENT:MUTED,false),MATCH,23,0);
        a.ellipsis(summary);
        if(selecting){
            TextView check=a.add(card,a.label("",15,TEXT,true),36,36,0);
            check.setGravity(Gravity.CENTER);checks.put(i.id,check);
        }else menu(card,i);
        photoAction(card,i,f);
    }
    private void iconCard(LinearLayout row,Item i){
        File f=photos?new File(a.dir,i.id):null;
        Look look=photos?null:data.find(i.id);
        if(!photos&&look==null)return;
        boolean selected=photos?(selecting?selection.contains(i.id):f.equals(a.current)):look.id.equals(a.chosen.id);
        LinearLayout card=a.add(row,a.group(true),0,MATCH,1);
        card.setSelected(selected);
        card.setBackground(a.box(PANEL,12,selected?ACCENT:0));
        a.pad(card,3,3);
        FrameLayout preview=a.add(card,new FrameLayout(a),MATCH,0,1);
        ImageView image=a.icon();
        preview.addView(image,new FrameLayout.LayoutParams(MATCH,MATCH));
        if(photos){
            loadPhoto(image,i,f);
            photoAction(card,i,f);
        }else{
            loadLook(image,look);
            a.action(card,"应用 "+i.name+"，长按拖入快捷栏",()->{dismiss();a.choose(look);});
            shelf.source(card,look);
            boolean pinned=data.onShelf(i.id);
            badge(preview,pinned?"✓":"＋",pinned?OK:TEXT,Gravity.START,
                    (pinned?"移出快捷栏 ":"加入快捷栏 ")+i.name,()->pin(look));
        }
        String caption=i.name;
        if(selecting){
            TextView check=badge(preview,"",TEXT,Gravity.END,"选择 "+i.name,()->toggle(i.id));
            check.setTextSize(14);checks.put(i.id,check);
            LibraryData.Grade grade=data.grade(f);
            caption=grade==null?"缺少 LUT":grade.title();
        }else badge(preview,"⋯",TEXT,Gravity.END,"管理 "+i.name,()->options(i));
        TextView name=a.add(card,a.label((i.favorite?"★ ":"")+caption,12,selected&&!selecting||i.favorite?ACCENT:TEXT,true),MATCH,25,0);
        name.setGravity(Gravity.CENTER);a.pad(name,3,0);a.ellipsis(name);
    }
    private TextView badge(FrameLayout preview,String text,int color,int side,String desc,Runnable fn){
        TextView chip=a.label(text,17,color,true);
        chip.setGravity(Gravity.CENTER);
        chip.setBackground(new android.graphics.drawable.InsetDrawable(a.box(0xbb101216,13,0),a.dp(5)));
        preview.addView(chip,new FrameLayout.LayoutParams(a.dp(36),a.dp(36),Gravity.TOP|side));
        a.action(chip,desc,fn);
        return chip;
    }
    private void lookCard(LinearLayout row,Item i){
        Look look=data.find(i.id);
        if(look==null)return;
        LinearLayout card=a.add(row,a.group(false),0,MATCH,1);
        card.setBackground(a.box(PANEL,12,look.id.equals(a.chosen.id)?ACCENT:0));
        a.pad(card,3,0);
        TextView handle=a.add(card,a.label("⠿",16,DIM,false),21,MATCH,0);
        handle.setGravity(Gravity.CENTER);
        ImageView image=a.add(card,a.icon(),67,56,0);
        loadLook(image,look);
        a.gap(card,10);
        LinearLayout text=a.add(card,a.group(true),0,56,1);
        TextView name=a.add(text,a.label(i.name,14,TEXT,true),MATCH,29,0);a.ellipsis(name);
        TextView summary=a.add(text,a.label(details(i),11,i.favorite?ACCENT:MUTED,false),MATCH,23,0);
        a.ellipsis(summary);
        boolean pinned=data.onShelf(i.id);
        TextView pin=a.add(card,a.label(pinned?"✓":"＋",18,pinned?OK:ACCENT,false),40,MATCH,0);
        pin.setGravity(Gravity.CENTER);
        a.action(pin,(pinned?"移出快捷栏 ":"加入快捷栏 ")+i.name,()->pin(look));
        menu(card,i);
        a.action(card,"应用 "+i.name+"，长按拖入快捷栏",()->{dismiss();a.choose(look);});
        shelf.source(card,look);
    }
    Collection<String> pageLookIds(){return new ArrayList<>(thumbnails.keySet());}
    void shelfLookIds(Set<String> ids){if(shelf!=null)shelf.visibleLookIds(ids);}
    void swatch(String id,Bitmap preview){
        if(shelf!=null)shelf.swatch(id,preview);
        ImageView tile=thumbnails.get(id);
        if(tile!=null)tile.setImageBitmap(preview);
    }
    private void pin(Look look){
        if(data.onShelf(look.id))data.unpin(look);else data.place(look,data.pinned().size());
        a.fillLookBar();shelfRefresh();rebuild(false);
    }

    private void options(Item i){
        Panel.Sheet sheet=a.new Sheet(photos?"照片信息":"管理 LUT");
        sheet.note(i.name+"    ·    "+i.origin);
        sheet.note("添加于 "+fullDate.format(new Date(i.added))+"    ·    "+(photos?"查看 ":"使用 ")+i.uses+" 次");
        if(i.last>0)sheet.note((photos?"上次查看 ":"上次使用 ")+fullDate.format(new Date(i.last)));
        option(sheet,"风格   ·   "+i.style,()->styleMenu(i));
        option(sheet,i.favorite?"取消收藏":"加入收藏",()->{data.favorite(photos,i);rebuild(false);});
        if(!photos){
            Look look=data.find(i.id);
            if(look!=null){
                option(sheet,data.onShelf(i.id)?"移出快捷栏":"加入快捷栏",()->pin(look));
                if(i.id.endsWith(".cube"))option(sheet,"从 LUT 库移除",()->remove(look));
            }
        }else{
            File file=new File(a.dir,i.id);
            LibraryData.Grade grade=data.grade(file);
            sheet.note("这张照片的调色  ·  "+(grade==null?"缺少 LUT":grade.title()));
            option(sheet,"分享调色照片",()->PhotoShare.recent(a,Collections.singleton(i.id)));
            option(sheet,"保留这张照片和调色",()->PhotoPicks.keep(a,file));
            sheet.note("保留会单独存一份文件和调色。收藏仅用于筛选，旧缓存仍会清理。");
        }
        sheet.show();
    }
    private void option(Panel.Sheet sheet,String title,Runnable run){
        a.gap(sheet.body,7);
        a.add(sheet.body,a.pill(title,TEXT,SOFT,()->{sheet.dismiss();run.run();}),MATCH,45,0);
    }
    private void remove(Look l){
        new Panel.Prompt(a).setTitle("移除 "+l.name+"？")
            .setMessage("将移除应用内色表和快捷栏位置。使用它的缓存照片会恢复原图，已保留的版本不受影响。")
            .setNegativeButton("取消",null).setPositiveButton("移除",(d,w)->{
                if(!new File(a.luts,l.id).delete()){a.toast("移除失败");return;}
                data.forget(l);a.removeLook(l);a.swatches.remove(l.id);
                if(l.id.equals(a.chosen.id))a.choose(Look.ORIGINAL);
                a.fillLookBar();shelfRefresh();rebuild(false);
            }).show();
    }
    private void styleMenu(Item item){
        LinkedHashSet<String> known=new LinkedHashSet<>(Arrays.asList(STYLES));
        for(boolean photos:new boolean[]{false,true})for(Item other:data.all(photos))known.add(other.style);
        List<String> names=new ArrayList<>(known);
        names.add(0,"自定义风格…");names.add(0,photos?"自动 · 跟随上次使用的 LUT":"自动 · 根据名称分类");
        new Panel.Prompt(a).setTitle("指定风格")
            .setItems(names.toArray(new String[0]),(d,index)->{
                if(index==1)customStyle(item);
                else applyStyle(item,index==0?null:names.get(index));
            }).show();
    }
    private void customStyle(Item item){
        EditText input=new EditText(a);input.setSingleLine(true);input.setHint("输入风格名称");
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});
        FrameLayout frame=new FrameLayout(a);a.pad(frame,22,6);
        frame.addView(input,new FrameLayout.LayoutParams(MATCH,WRAP));
        AlertDialog dialog=new Panel.Prompt(a).setTitle("自定义风格").setView(frame)
            .setNegativeButton("取消",null).setPositiveButton("保存",null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String name=input.getText().toString().trim();
            if(name.isEmpty()){input.setError("请填写风格名称");return;}
            applyStyle(item,name);dialog.dismiss();
        });
    }
    private void applyStyle(Item item,String value){
        data.tag(photos,item,value);
        folded.clear();rebuild(false);
    }
}
