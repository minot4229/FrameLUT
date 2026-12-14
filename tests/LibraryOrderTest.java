package studio.framelut;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.GregorianCalendar;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import studio.framelut.LibraryOrder.Group;
import studio.framelut.LibraryOrder.Item;
import studio.framelut.LibraryOrder.Sort;

/** Pure JVM tests using only invented library entries. */
public final class LibraryOrderTest {
    private static void eq(Object actual,Object expected){
        if(!expected.equals(actual))throw new AssertionError("Expected "+expected+", got "+actual);
    }
    private static Item item(String id,String name){
        return new Item(id,name,"胶片","导入",0,0,0,false);
    }
    private static String ids(List<Item> items){
        StringBuilder out=new StringBuilder();
        for(Item i:items)out.append(i.id);
        return out.toString();
    }
    private static String sorted(List<Item> items,Sort sort,boolean desc){
        return ids(LibraryOrder.sections(items,Group.NONE,sort,desc).get(""));
    }
    private static List<String> keys(Map<String,?> grouped){return new ArrayList<>(grouped.keySet());}
    private static long time(int month,int day,int hour){
        return new GregorianCalendar(2026,month-1,day,hour,0).getTimeInMillis();
    }
    private static void classification(){
        for(Group g:Group.values())eq(g.toString(),g.label);
        for(Sort s:Sort.values())eq(s.toString(),s.label);
        List<String> styles=Arrays.asList(LibraryOrder.STYLES);
        eq(new HashSet<>(styles).size(),styles.size());
        String[][] examples={
            {"阿莱","阿莱电影版","ARRI_LogC3-709","ARRILogC4","ALEXA_35","ＡＲＲＩ_2"},
            {"松下","松下 V-Log","panasonic-709","LUMIX S5"},
            {"宝丽来胶片","宝丽来胶片2","拍立得_复古","Polaroid600 Film","Instax 03"},
            {"富士","富士胶片","FUJIFILM_Film","FujiFilm Classic","Velvia50"},
            {"柯达","柯达电影胶片","KodakPortra400","Portra 160","Kodachrome64"},
            {"电影","电影胶片","Cinematic_02"},{"胶片","胶片 3","Film_40"},
            {"黑白","黑白胶片","B&W","BlackAndWhite","Monochrome"},
            {"未分类",null,"","未命名_001","carriage","marriage","Filmora","monologue","warrior","logcat","bwood"}
        };
        for(String[] row:examples){
            eq(styles.contains(row[0]),true);
            for(int i=1;i<row.length;i++)eq(LibraryOrder.guess(row[i]),row[0]);
        }
    }
    private static void nameOrder(){
        List<Item> data=Arrays.asList(item("a","胶片10-V2"),item("b","胶片2-V11"),
                item("c","胶片2-V3"),item("d","胶片02-V3"),item("e","胶片2-V100000000000000000000000"));
        eq(sorted(data,Sort.NAME,false),"cdbea");
        eq(sorted(data,Sort.NAME,true),"aebdc");
        eq(ids(data),"abcde");
        eq(sorted(Arrays.asList(item("a","松下"),item("b","阿莱")),Sort.NAME,false),"ba");
        eq(sorted(Arrays.asList(item("a","LUT12"),item("b","LUT2"),item("c","LUT0")),Sort.NAME,false),"cba");
        List<Item> ties=Arrays.asList(item("b","LUT2"),item("a","LUT2"),item("c","LUT10"));
        eq(sorted(ties,Sort.USES,true),"abc");
        eq(sorted(ties,Sort.NAME,true),"cab");
        eq(LibraryOrder.sections(Collections.emptyList(),Group.NONE,Sort.NAME,false).isEmpty(),true);
    }
    private static void sections(){
        Item a=new Item("a","阿莱 10","阿莱","内置",time(1,31,23),40,10,true);
        Item b=new Item("b","阿莱 2","阿莱","内置",time(2,1,0),10,20,false);
        Item c=new Item("c","富士","富士","导入",time(2,1,3),30,1,true);
        Item d=new Item("d","松下","松下","导入",time(2,2,4),20,9,false);
        Item e=new Item("e","12",null,null,0,0,0,false);
        Item f=new Item("f","!","自定义","导入",time(2,2,6),70,2,false);
        List<Item> items=Collections.unmodifiableList(Arrays.asList(f,c,e,a,b,d));
        eq(sorted(items,Sort.USES,true),"badfce");
        eq(sorted(items,Sort.USES,false),"ecfdab");
        eq(sorted(items,Sort.ADDED,true),"fdcbae");
        eq(sorted(items,Sort.LAST,false),"ebdcaf");
        eq(sorted(Arrays.asList(c,a,d),Sort.STYLE,false),"acd");
        eq(sorted(Arrays.asList(c,a,d),Sort.STYLE,true),"dca");
        for(Group group:Group.values()){
            LinkedHashMap<String,List<Item>> asc=LibraryOrder.sections(items,group,Sort.USES,false);
            LinkedHashMap<String,List<Item>> desc=LibraryOrder.sections(items,group,Sort.USES,true);
            eq(keys(asc),keys(desc));
            HashSet<Item> found=new HashSet<>();
            for(List<Item> section:asc.values())for(Item it:section)eq(found.add(it),true);
            eq(found,new HashSet<>(items));
        }
        Map<String,List<Item>> days=LibraryOrder.sections(items,Group.DAY,Sort.USES,true);
        eq(keys(days),Arrays.asList("2026年02月02日","2026年02月01日","2026年01月31日","未知日期"));
        eq(ids(days.get("2026年02月01日")),"bc");
        eq(keys(LibraryOrder.sections(items,Group.MONTH,Sort.NAME,false)),
                Arrays.asList("2026年02月","2026年01月","未知日期"));
        Map<String,List<Item>> style=LibraryOrder.sections(items,Group.STYLE,Sort.NAME,false);
        eq(keys(style),Arrays.asList("阿莱","松下","富士","自定义","未分类"));
        eq(ids(style.get("阿莱")),"ba");
        eq(keys(LibraryOrder.sections(items,Group.FAVORITE,Sort.USES,false)),Arrays.asList("已收藏","未收藏"));
        eq(keys(LibraryOrder.sections(items,Group.ORIGIN,Sort.USES,true)),Arrays.asList("内置","导入","未知来源"));
        List<String> frequency=new ArrayList<>();
        for(List<Item> list:LibraryOrder.sections(items,Group.FREQUENCY,Sort.USES,true).values())
            frequency.add(ids(list));
        eq(frequency,Arrays.asList("ba","df","c","e"));
        eq(keys(LibraryOrder.sections(items,Group.INITIAL,Sort.NAME,true)),Arrays.asList("A","F","S","0–9","#"));
        eq(keys(LibraryOrder.sections(Arrays.asList(item("1","  arri"),item("2","徕卡"),item("3","Ｚoom")),
                Group.INITIAL,Sort.NAME,false)),Arrays.asList("A","L","Z"));
        eq(ids(items),"fceabd");
    }
    private static void placement(){
        List<String> order=Collections.unmodifiableList(Arrays.asList("a","b","c","d"));
        eq(LibraryOrder.place(order,"b",3),Arrays.asList("a","c","b","d"));
        eq(LibraryOrder.place(order,"c",1),Arrays.asList("a","c","b","d"));
        eq(LibraryOrder.place(order,"b",1),order);
        eq(LibraryOrder.place(order,"b",2),order);
        eq(LibraryOrder.place(order,"a",4),Arrays.asList("b","c","d","a"));
        eq(LibraryOrder.place(order,"d",-5),Arrays.asList("d","a","b","c"));
        eq(LibraryOrder.place(order,"x",100),Arrays.asList("a","b","c","d","x"));
        eq(LibraryOrder.place(Arrays.asList("a","b","a","c"),"a",4),Arrays.asList("b","c","a"));
        eq(LibraryOrder.place(Collections.emptyList(),"x",0),Collections.singletonList("x"));
        eq(order,Arrays.asList("a","b","c","d"));
    }
    public static void main(String[] args){
        classification();nameOrder();sections();placement();
        System.out.println("PASS: LUT classification, natural sorting, grouping and placement");
    }
}
