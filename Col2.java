import java.text.*; import java.util.*;
public class Col2 { record C(String id,String n){}
 public static void main(String[] a){
 Random r=new Random(7);
 String[] n={"Álvaro","alvaro","Alvaro "," ana","Ana","ANA","Ângela","José","Jose","João","joao","Zé","ze","Çelia","Celia","","~x","123","D'Ávila","Davila","Ana Lú","Ana-Lu"};
 List<C> l=new ArrayList<>(); for(int i=0;i<400;i++){String id="id"+r.nextInt(100000)+"-"+i; String x=n[r.nextInt(n.length)]; l.add(new C(id,x+(r.nextBoolean()?"":" "+n[r.nextInt(n.length)])));}
 Collator c=Collator.getInstance(Locale.forLanguageTag("pt-BR")); c.setStrength(Collator.SECONDARY); c.setDecomposition(Collator.CANONICAL_DECOMPOSITION);
 Comparator<C> par=(p,q)->{String x=p.n().trim(),y=q.n().trim();int z=c.compare(x,y); if(z!=0)return z; z=x.compareTo(y); return z!=0?z:p.id().compareTo(q.id());};
 Comparator<C> key=(p,q)->{String x=p.n().trim(),y=q.n().trim();int z=c.getCollationKey(x).compareTo(c.getCollationKey(y)); if(z!=0)return z; z=x.compareTo(y); return z!=0?z:p.id().compareTo(q.id());};
 List<C> e=new ArrayList<>(l), k=new ArrayList<>(l); e.sort(par); k.sort(key); System.out.println("iguais "+e.equals(k));
 int d=0; for(C x:l)for(C y:l) if(Integer.signum(c.compare(x.n().trim(),y.n().trim()))!=Integer.signum(c.getCollationKey(x.n().trim()).compareTo(c.getCollationKey(y.n().trim())))){d++; if(d<8)System.out.println("["+x.n().trim()+"] ["+y.n().trim()+"] par "+c.compare(x.n().trim(),y.n().trim()));} System.out.println("dif "+d);
}}
