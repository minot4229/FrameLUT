package studio.framelut;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.util.*;
import static studio.framelut.LibraryOrder.*;

/** Per-device catalogue. The order of the quick strip is independent of library searches. */
final class LibraryData {
    private static final String DB="catalog_v1", SLOTS="slots";
    private final MainActivity a;
    final SharedPreferences db;
    private final long installed;
    private final List<String> slots=new ArrayList<>();

    LibraryData(MainActivity activity){
        a=activity;
        db=a.getSharedPreferences(DB,Context.MODE_PRIVATE);
        // The previous release had one slider value, meaningful only for its last selected LUT.
        if(a.prefs.contains("amount")){
            String key=prefix(false,a.restoreId)+"strength";
            if(!a.restoreId.equals(Look.ORIGINAL.id)&&!db.contains(key))
                db.edit().putInt(key,a.prefs.getInt("amount",100)).apply();
            a.prefs.edit().remove("amount").apply();
        }
        long when=0;
        try{when=a.getPackageManager().getPackageInfo(a.getPackageName(),0).firstInstallTime;}
        catch(Exception ignored){}
        installed=when;
        // On first upgrade, keep the strip users already have, including older imports
        // that the worker has yet to decode. New imports are available from the library.
        if(!db.contains(SLOTS)){
            for(Look l:a.looks.values())if(l!=Look.ORIGINAL)slots.add(l.id);
            String[] files=a.luts.list((dir,name)->name.endsWith(".cube"));
            if(files!=null){Arrays.sort(files);Collections.addAll(slots,files);}
            writeSlots();
        }else{
            Set<String> seen=new HashSet<>();
            for(String id:db.getString(SLOTS,"").split("\n"))
                if(!id.isEmpty()&&!id.equals(Look.ORIGINAL.id)&&seen.add(id))slots.add(id);
        }
    }
    private void writeSlots(){db.edit().putString(SLOTS,String.join("\n",slots)).apply();}
    Look find(String id){
        return a.looks.get(id);
    }
    List<Look> pinned(){
        List<Look> list=new ArrayList<>();
        for(String id:slots){Look l=find(id);if(l!=null&&l!=Look.ORIGINAL)list.add(l);}
        return list;
    }
    List<Look> strip(){
        List<Look> list=pinned();list.add(0,Look.ORIGINAL);return list;
    }
    boolean onShelf(String id){return slots.contains(id);}
    void place(Look l,int beforeIndex){
        if(l==Look.ORIGINAL||find(l.id)!=l)return;
        List<Look> visible=pinned();
        int idx=beforeIndex>=0&&beforeIndex<visible.size()?slots.indexOf(visible.get(beforeIndex).id):slots.size();
        List<String> next=LibraryOrder.place(slots,l.id,idx);
        slots.clear();slots.addAll(next);writeSlots();
    }
    void unpin(Look l){if(slots.remove(l.id))writeSlots();}
    void forget(Look l){
        unpin(l);
        String key=prefix(false,l.id);
        SharedPreferences.Editor e=db.edit();
        for(String k:db.getAll().keySet()){
            if(k.startsWith(key)||k.startsWith("p/")&&k.endsWith("/lut")&&l.id.equals(db.getString(k,"")))e.remove(k);
        }
        e.apply();
    }

    private static String prefix(boolean photo,String id){return (photo?"p/":"l/")+id+"/";}
    static void received(Context ctx,File file,String source){
        ctx.getSharedPreferences(DB,Context.MODE_PRIVATE).edit()
                .putString(prefix(true,file.getName())+"origin",source).apply();
    }
    void prune(File[] history){
        Set<String> live=new HashSet<>();
        for(File f:history)live.add(f.getName());
        SharedPreferences.Editor clean=null;
        for(String key:db.getAll().keySet()){
            if(!key.startsWith("p/"))continue;
            int slash=key.indexOf('/',2);
            if(slash>2&&!live.contains(key.substring(2,slash))){
                if(clean==null)clean=db.edit();
                clean.remove(key);
            }
        }
        if(clean!=null)clean.apply();
    }
    private void record(boolean photo,String id){
        String key=prefix(photo,id);
        int times=db.getInt(key+"uses",0);
        db.edit().putInt(key+"uses",times==Integer.MAX_VALUE?times:times+1)
                .putLong(key+"last",System.currentTimeMillis()).apply();
    }
    void viewed(File photo){record(true,photo.getName());}
    void selected(Look l,File photo){
        if(l!=Look.ORIGINAL)record(false,l.id);
        if(photo!=null)rememberLook(photo,l);
    }
    void rememberLook(File file,Look l){
        String key=prefix(true,file.getName());
        db.edit().putString(key+"lut",l.id).putString(key+"lastStyle",style(l)).apply();
    }
    int strength(Look l){
        return l==Look.ORIGINAL?0:db.getInt(prefix(false,l.id)+"strength",100);
    }
    void strength(Look l,int value){
        if(l!=Look.ORIGINAL&&value>=0&&value<=100)
            db.edit().putInt(prefix(false,l.id)+"strength",value).apply();
    }
    void packStrengths(Map<Look,Integer> defaults){
        if(defaults.isEmpty())return;
        SharedPreferences.Editor edit=db.edit();
        for(Map.Entry<Look,Integer> entry:defaults.entrySet()){
            String key=prefix(false,entry.getKey().id)+"strength";
            if(!db.contains(key))edit.putInt(key,entry.getValue());
        }
        edit.apply();
    }
    void favorite(boolean photo,Item item){db.edit().putBoolean(prefix(photo,item.id)+"fav",!item.favorite).apply();}
    void tag(boolean photo,Item item,String value){
        String key=prefix(photo,item.id)+"style";
        if(value==null||value.trim().isEmpty())db.edit().remove(key).apply();
        else db.edit().putString(key,value.trim()).apply();
    }
    String style(Look l){
        if(l==Look.ORIGINAL)return "原图";
        String preset;
        switch(l.id){
            case "p0":preset="胶片";break;
            case "p1":preset="电影";break;
            case "p2":preset="冷调";break;
            case "p3":preset="黑白";break;
            default:preset=guess(l.name);
        }
        return db.getString(prefix(false,l.id)+"style",preset);
    }
    private String photoStyle(String id){
        String key=prefix(true,id);
        Look l=find(db.getString(key+"lut",""));
        return db.getString(key+"style",l==null?db.getString(key+"lastStyle","未分类"):style(l));
    }
    private Item item(boolean photo,String id,String name,String style,String origin,long date){
        String key=prefix(photo,id);
        return new Item(id,name,style,origin,date,db.getLong(key+"last",0),db.getInt(key+"uses",0),db.getBoolean(key+"fav",false));
    }
    List<Item> all(boolean photos){
        List<Item> items=new ArrayList<>();
        if(photos){
            for(File f:PhotoStore.history(a.dir)){
                String id=f.getName();
                long date;
                try{date=Long.parseLong(id.substring(0,id.indexOf('_')));}catch(NumberFormatException e){date=f.lastModified();}
                items.add(item(true,id,PhotoStore.label(f),photoStyle(id),
                        db.getString(prefix(true,id)+"origin","历史缓存"),date));
            }
        }else for(Look l:a.looks.values()){
            if(l==Look.ORIGINAL)continue;
            boolean custom=l.id.endsWith(".cube");
            items.add(item(false,l.id,l.name,style(l),custom?"导入":"内置",
                    custom?l.added:installed));
        }
        return items;
    }
}
