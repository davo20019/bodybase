package dev.loor.night;

import android.content.Context;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Foods eaten often: a name and one label photo each, kept only on this phone until added to a meal. */
final class UsualFoods {
    static final int MAX=20,MAX_NAME=40;
    record Food(String id,String name){}

    private static File dir(Context c){return new File(c.getNoBackupFilesDir(),"usual-foods");}
    private static File file(Context c,String id){return new File(dir(c),id+".jpg");}
    private static android.content.SharedPreferences names(Context c){return c.getSharedPreferences("usual-foods",0);}

    static List<Food> all(Context c){
        var out=new ArrayList<Food>();
        for(var e:names(c).getAll().entrySet())
            if(e.getValue() instanceof String name&&file(c,e.getKey()).isFile())out.add(new Food(e.getKey(),name));
        out.sort(Comparator.comparing(Food::name,String.CASE_INSENSITIVE_ORDER));
        return out;
    }
    static byte[] photo(Context c,Food f)throws IOException{return Files.readAllBytes(file(c,f.id()).toPath());}
    /** The photo is complete on disk before its name makes it visible. */
    static void keep(Context c,String name,byte[] jpeg)throws IOException{
        if(name.isBlank()||name.length()>MAX_NAME||all(c).size()>=MAX)throw new IOException();
        if(!dir(c).isDirectory()&&!dir(c).mkdirs())throw new IOException();
        String id=UUID.randomUUID().toString();
        File tmp=File.createTempFile("usual-",".tmp",dir(c));
        try{
            try(FileOutputStream out=new FileOutputStream(tmp)){out.write(jpeg);out.getFD().sync();}
            Files.move(tmp.toPath(),file(c,id).toPath(),StandardCopyOption.ATOMIC_MOVE);
        }finally{tmp.delete();}
        if(!names(c).edit().putString(id,name).commit()){file(c,id).delete();throw new IOException();}
    }
    static void forget(Context c,Food f){names(c).edit().remove(f.id()).commit();file(c,f.id()).delete();}
}
