package studio.framelut;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.net.Uri;
import android.provider.MediaStore;
import android.text.format.Formatter;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static studio.framelut.Panel.*;
import studio.framelut.PickStore.Pick;

/** App-private saved versions and explicit exports to the public gallery. */
final class PhotoPicks {
    static void keepCurrent(MainActivity a){
        if(ready(a))keep(a,a.current);
    }
    private static boolean ready(MainActivity a){
        if(a.current==null||a.monitor.showing()){a.toast("请先回看一张照片");return false;}
        if(a.waiting||a.busy||a.requestedLook!=null){a.toast("正在载入，请稍后重试");return false;}
        return true;
    }
    static void keep(MainActivity a,File file){
        if(a.requestedLook!=null){a.toast("正在载入 LUT，请稍后重试");return;}
        LibraryData.Grade grade=a.library.grade(file);
        if(grade==null){a.toast("照片的 LUT 不可用，请重新选择调色");return;}
        a.toast("正在保留照片和调色…");
        a.io.execute(()->{
            try{
                new PickStore(a.getFilesDir()).keep(file,PhotoStore.label(file),grade.look,grade.amount);
                a.post(()->a.toast("已保留到本机，清空缓存不会移除"));
            }catch(IOException|RuntimeException e){
                String msg=file.isFile()?"保留失败，请检查存储空间和 LUT":"照片已从缓存移除";
                a.post(()->a.toast(msg));
            }
        });
    }
    static void show(MainActivity a){
        a.io.execute(()->{
            List<Pick> items=new PickStore(a.getFilesDir()).list();
            long bytes=0;
            for(Pick pick:items)bytes+=pick.bytes();
            String size=Formatter.formatFileSize(a,bytes);
            a.post(()->new PhotoPicks(a,items,size).sheet.show());
        });
    }

    private static final int PAGE=12;
    private final MainActivity a;
    private final List<Pick> items;
    private final Set<Pick> selected=new LinkedHashSet<>();
    private final Panel.Sheet sheet;
    private final LinearLayout rows;
    private final TextView all,export,share,remove;
    private volatile int epoch;

    private PhotoPicks(MainActivity a,List<Pick> items,String size){
        this.a=a;this.items=items;
        sheet=a.new Sheet("已保留的照片");
        sheet.dismissAction=()->epoch++;
        sheet.note(items.size()+" 张 · "+size+" · 仅存本机，卸载应用会移除。");
        if(items.isEmpty())sheet.note("回看照片时点「保留照片和调色」，即可单独保存收到的文件、LUT 和强度。");
        else sheet.note("点缩略图查看调色。分享长边最高 2560 像素，导出按接收尺寸生成 JPEG，均不含原片 EXIF。");
        LinearLayout bar=a.add(sheet.body,a.group(false),MATCH,44,0);
        all=button(bar,"全选",TEXT,()->{
            if(selected.size()==items.size())selected.clear();else selected.addAll(items);
            render(currentPage);
        });
        share=button(bar,"分享",ACCENT,()->PhotoShare.saved(a,selected));
        export=button(bar,"导出",TEXT,()->exportSaved(selected));
        remove=button(bar,"移除",TEXT,this::confirmRemove);
        if(items.isEmpty())bar.setVisibility(View.GONE);
        rows=a.add(sheet.body,a.group(true),MATCH,WRAP,0);
        render(0);
    }
    private int currentPage;
    private TextView button(LinearLayout bar,String title,int color,Runnable fn){
        TextView b=a.add(bar,a.pill(title,color,SOFT,fn),0,38,1);a.pad(b,3,0);
        a.gap(bar,4);return b;
    }
    private void update(){
        all.setText(selected.size()==items.size()?"取消全选":"全选");
        all.setContentDescription(all.getText());
        share.setText("分享 "+selected.size());share.setContentDescription("分享 "+selected.size()+" 张");
        export.setContentDescription("导出 "+selected.size()+" 张");
        for(TextView b:new TextView[]{share,export,remove}){
            b.setEnabled(!selected.isEmpty());b.setAlpha(selected.isEmpty()?.45f:1f);
        }
    }
    private void render(int page){
        int ticket=++epoch;
        currentPage=page;
        rows.removeAllViews();update();
        if(items.size()>PAGE){
            LinearLayout nav=a.add(rows,a.group(false),MATCH,44,0);
            button(nav,"上一页",TEXT,()->render(page-1)).setEnabled(page>0);
            TextView label=a.add(nav,a.label((page+1)+" / "+((items.size()+PAGE-1)/PAGE),13,MUTED,false),0,MATCH,1);
            label.setGravity(Gravity.CENTER);
            button(nav,"下一页",TEXT,()->render(page+1)).setEnabled((page+1)*PAGE<items.size());
        }
        SimpleDateFormat date=new SimpleDateFormat("MM/dd HH:mm",Locale.CHINA);
        for(int i=page*PAGE;i<Math.min(items.size(),(page+1)*PAGE);i++){
            Pick pick=items.get(i);
            LinearLayout row=a.add(rows,a.group(false),MATCH,72,0);
            ImageView image=a.add(row,a.icon(),68,56,0);
            a.action(image,"查看调色 "+pick.name,()->preview(pick));
            LinearLayout info=a.add(row,a.group(true),0,56,1);a.pad(info,9,0);
            a.ellipsis(a.add(info,a.label(pick.name,14,TEXT,true),MATCH,28,0));
            a.ellipsis(a.add(info,a.label(pick.grade()+" · "+date.format(new Date(pick.added)),12,MUTED,false),MATCH,26,0));
            CheckBox check=a.add(row,new CheckBox(a),44,56,0);
            check.setChecked(selected.contains(pick));check.setContentDescription("选择 "+pick.name);
            check.setOnCheckedChangeListener((v,on)->{if(on)selected.add(pick);else selected.remove(pick);update();});
            a.action(info,pick.name+" "+pick.grade(),check::toggle);
            a.thumbs.execute(()->{
                if(ticket!=epoch||a.closed)return;
                try{
                    Bitmap thumb=PhotoStore.graded(pick.source,216,pick.resolve(),pick.amount,()->ticket!=epoch||a.closed);
                    a.post(()->{if(ticket==epoch)image.setImageBitmap(thumb);});
                }catch(IOException|RuntimeException|OutOfMemoryError ignored){}
            });
        }
    }
    private void preview(Pick pick){
        ImageView image=new ImageView(a);image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setAdjustViewBounds(true);image.setContentDescription(pick.name);
        AlertDialog dialog=new Panel.Prompt(a).setTitle(pick.grade()).setView(image)
            .setPositiveButton("导出 JPEG",(d,w)->exportSaved(Collections.singletonList(pick)))
            .setNeutralButton("分享",(d,w)->PhotoShare.saved(a,Collections.singletonList(pick)))
            .setNegativeButton("返回",null).show();
        AtomicBoolean closed=new AtomicBoolean();
        dialog.setOnDismissListener(d->closed.set(true));
        a.io.execute(()->{
            try{
                Bitmap bit=PhotoStore.graded(pick.source,PhotoStore.LONG_EDGE,pick.resolve(),pick.amount,()->a.closed||closed.get());
                a.post(()->{if(!closed.get())image.setImageBitmap(bit);});
            }catch(IOException|RuntimeException|OutOfMemoryError bad){
                a.post(()->{if(!closed.get()){dialog.dismiss();a.toast("无法载入保留的照片或 LUT");}});
            }
        });
    }
    private void confirmRemove(){
        List<Pick> batch=new ArrayList<>(selected);
        if(batch.isEmpty())return;
        new Panel.Prompt(a).setTitle("移除 "+batch.size()+" 张保留的照片？")
            .setMessage("这些本机副本和保存的调色将被永久移除。系统相册、相机和预览缓存不受影响。")
            .setNegativeButton("取消",null).setPositiveButton("移除",(d,w)->{
                sheet.dismiss();
                a.io.execute(()->{
                    int count=0;
                    for(Pick p:batch)if(p.remove())count++;
                    String msg="已移除 "+count+" 张"+(count==batch.size()?"":"，失败 "+(batch.size()-count)+" 张");
                    a.post(()->{a.toast(msg);show(a);});
                });
            }).show();
    }

    private interface Export {void write(AtomicBoolean cancel)throws IOException;}
    private void exportSaved(Collection<Pick> picks){
        if(picks.isEmpty())return;
        List<Export> batch=new ArrayList<>();
        // Resolve copied LUTs lazily on the worker, one at a time.
        for(Pick p:picks)batch.add(cancel->save(a,p.source,p.resolve(),p.amount,cancel));
        runExport(a,batch);
    }
    static void exportCurrent(MainActivity a){
        if(!ready(a))return;
        File source=a.current;
        Look table=a.renderLook;
        int amount=a.amount;
        runExport(a,Collections.singletonList(cancel->save(a,source,table,amount,cancel)));
    }
    private static void runExport(MainActivity a,List<Export> batch){
        int total=batch.size();
        AtomicBoolean cancel=new AtomicBoolean();
        AlertDialog progress=new Panel.Prompt(a).setTitle("按接收尺寸导出 JPEG")
            .setMessage("正在准备 "+total+" 张照片…").setCancelable(false)
            .setNegativeButton("停止",(d,w)->cancel.set(true)).show();
        a.io.execute(()->{
            int done=0,failed=0;
            String reason="";
            for(int i=0;i<total&&!cancel.get()&&!a.closed;i++){
                String status="正在导出 "+(i+1)+" / "+total+" · 不含原片 EXIF";
                a.post(()->progress.setMessage(status));
                try{
                    batch.get(i).write(cancel);
                    done++;
                }catch(InterruptedIOException stopped){if(cancel.get()||a.closed)break;failed++;reason="读取中断";}
                catch(LowMemory memory){failed++;reason="可用内存不足";}
                catch(OutOfMemoryError memory){failed++;reason="内存不足，已停止";break;}
                catch(IOException|RuntimeException problem){failed++;reason="请检查文件、LUT 或剩余空间";}
            }
            String msg=(cancel.get()?"已停止，":"")+"已导出 "+done+" 张到相册 FrameLUT"+
                    (failed>0?"，失败 "+failed+" 张 · "+reason:"")+
                    (total>done+failed?"，未处理 "+(total-done-failed)+" 张":"");
            a.post(()->{progress.dismiss();a.toast(msg);});
        });
    }
    private static final class LowMemory extends IOException {}
    private static void save(MainActivity a,File source,Look look,int amount,AtomicBoolean cancel)throws IOException{
        int[] size=PhotoStore.dimensions(source);
        ActivityManager.MemoryInfo memory=new ActivityManager.MemoryInfo();
        a.getSystemService(ActivityManager.class).getMemoryInfo(memory);
        // Pixels for a software bitmap are native allocations on all supported Android versions.
        // Leave room for the decoder, EXIF rotation, scratch buffers and JPEG compression.
        long pixels=(long)size[0]*size[1]*4;
        if(memory.lowMemory||pixels+Math.max(24L<<20,pixels/2)>memory.availMem-memory.threshold)throw new LowMemory();
        Bitmap image=PhotoStore.graded(source,Integer.MAX_VALUE,look,amount,()->cancel.get()||a.closed);
        try{writeJpeg(a,image,cancel);}finally{image.recycle();}
    }
    static void writeJpeg(MainActivity a,Bitmap image,AtomicBoolean cancel)throws IOException{
        ContentResolver resolver=a.getContentResolver();
        Uri item=null;
        try{
            if(cancel.get()||a.closed)throw new InterruptedIOException();
            ContentValues cv=new ContentValues();
            String name="FrameLUT_"+new SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.ROOT).format(new Date())+".jpg";
            cv.put(MediaStore.Images.Media.DISPLAY_NAME,name);
            cv.put(MediaStore.Images.Media.MIME_TYPE,"image/jpeg");
            cv.put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FrameLUT");
            cv.put(MediaStore.Images.Media.IS_PENDING,1);
            item=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,cv);
            if(item==null)throw new IOException();
            try(OutputStream stream=resolver.openOutputStream(item)){
                if(stream==null||!image.compress(Bitmap.CompressFormat.JPEG,95,stream))throw new IOException();
            }
            if(cancel.get()||a.closed)throw new InterruptedIOException();
            cv.clear();cv.put(MediaStore.Images.Media.IS_PENDING,0);
            if(resolver.update(item,cv,null,null)!=1)throw new IOException();
            item=null;
        }finally{
            if(item!=null)try{resolver.delete(item,null,null);}catch(RuntimeException ignored){}
        }
    }
}
