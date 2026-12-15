package studio.framelut;

import android.app.AlertDialog;
import android.content.*;
import android.graphics.Bitmap;
import android.net.Uri;
import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Snapshot the selection on the UI thread. Resolve and render one LUT and image at a time. */
final class PhotoShare {
    interface Photo { Bitmap render(BooleanSupplier stop)throws IOException; }
    private final MainActivity a;
    private final List<Photo> batch;
    private final List<File> files=new ArrayList<>();
    private volatile boolean stopped;
    private AlertDialog progress;

    static void current(MainActivity a){
        if(a.current==null||a.monitor.showing()||a.waiting||a.busy||a.requestedLook!=null)return;
        recent(a,Collections.singleton(a.current.getName()));
    }
    static void recent(MainActivity a,Collection<String> ids){
        List<Photo> photos=new ArrayList<>();
        for(String id:ids){
            File file=new File(a.dir,id);
            LibraryData.Grade grade=a.library.grade(file);
            if(grade==null){a.toast("有照片缺少 LUT，请先重新选择调色");return;}
            photos.add(stop->PhotoStore.graded(file,PhotoStore.LONG_EDGE,
                    a.lookStore.resolve(grade.look),grade.amount,stop));
        }
        new PhotoShare(a,photos).start();
    }
    static void saved(MainActivity a,Collection<PickStore.Pick> picks){
        List<Photo> photos=new ArrayList<>();
        for(PickStore.Pick pick:picks)
            photos.add(stop->PhotoStore.graded(pick.source,PhotoStore.LONG_EDGE,pick.resolve(),pick.amount,stop));
        new PhotoShare(a,photos).start();
    }
    private PhotoShare(MainActivity activity,List<Photo> photos){a=activity;batch=photos;}
    private void start(){
        if(batch.isEmpty()||a.sharing!=null)return;
        if(a.monitor.active()||a.direct.active()){
            new Panel.Prompt(a).setTitle("继续分享？")
                .setMessage("切到其他应用会结束监看或断开相机直连。请先等照片传输完成。")
                .setPositiveButton("继续分享",(d,w)->prepare()).setNegativeButton("取消",null).show();
        }else prepare();
    }
    private void prepare(){
        a.sharing=this;
        progress=new Panel.Prompt(a).setTitle("准备分享")
            .setMessage("正在准备 "+batch.size()+" 张照片…")
            .setNegativeButton("取消",(d,w)->cancel()).setOnCancelListener(d->cancel()).show();
        a.io.execute(this::render);
    }
    void cancel(){
        stopped=true;
        progress.dismiss();
        if(a.sharing==this)a.sharing=null;
    }
    private boolean cancelled(){return stopped||a.closed;}
    private void render(){
        String error=null;
        int index=0;
        try{
            ShareProvider.purge(a);
            for(Photo photo:batch){
                if(cancelled())break;
                String status="正在调色  "+(++index)+" / "+batch.size()+" 张";
                a.post(()->{if(!stopped)progress.setMessage(status);});
                Bitmap image=photo.render(this::cancelled);
                try{
                    if(cancelled())break;
                    File file=ShareProvider.create(a);
                    files.add(file);
                    try(OutputStream stream=new BufferedOutputStream(new FileOutputStream(file))){
                        if(!image.compress(Bitmap.CompressFormat.JPEG,95,stream))throw new IOException();
                    }
                }finally{image.recycle();}
            }
        }catch(OutOfMemoryError e){error="内存不足，已停止分享";}
        catch(IOException|RuntimeException e){error=(index==0?"无法准备分享":"无法准备第 "+index+" 张")+"，请检查照片、LUT 和剩余空间";}
        if(cancelled()){discard();return;}
        String problem=error;
        a.post(()->{
            progress.dismiss();
            if(a.sharing==this)a.sharing=null;
            if(!stopped&&problem==null){
                try{a.startActivity(chooser(a,files));return;}
                catch(ActivityNotFoundException|SecurityException e){a.toast("无法打开系统分享菜单");}
            }else if(!stopped)a.toast(problem);
            a.io.execute(this::discard);
        });
    }
    private void discard(){for(File file:files)file.delete();}

    static Intent chooser(Context context,List<File> files){
        ArrayList<Uri> uris=new ArrayList<>();
        for(File f:files)uris.add(ShareProvider.uri(context,f));
        boolean single=uris.size()==1;
        Intent send=new Intent(single?Intent.ACTION_SEND:Intent.ACTION_SEND_MULTIPLE);
        send.setType(ShareProvider.MIME);
        if(single)send.putExtra(Intent.EXTRA_STREAM,uris.get(0));
        else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris);
        ClipData clip=new ClipData("FrameLUT",new String[]{ShareProvider.MIME},new ClipData.Item(uris.get(0)));
        for(int i=1;i<uris.size();i++)clip.addItem(new ClipData.Item(uris.get(i)));
        send.setClipData(clip);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return Intent.createChooser(send,null);
    }
}
