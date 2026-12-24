import java.util.regex.*;import java.util.*;
public class Rx{public static void main(String[] a)throws Exception{java.io.PrintStream o=new java.io.PrintStream(System.out,true,"UTF-8");
String E="[^\\p{L}\\p{N}\\s!-/:-@\\[-`\\{-~\u2013\u2014\u2026]+";
Pattern r=Pattern.compile("^(?:reagiu\\s+com\\s+"+E+"\\s+(?:a|\u00e0|ao|\u00e0s|aos)|reacted\\s+"+E+"\\s+to|reaccion[o\u00f3]\\s+con\\s+"+E+"\\s+(?:a|al))\\s+\\S");
int ruim=0;for(String l:java.nio.file.Files.readAllLines(java.nio.file.Paths.get(a[0]),java.nio.charset.StandardCharsets.UTF_8)){if(l.length()<3)continue;boolean q=l.charAt(0)=='S';String b=l.substring(2);String n=b.trim().replace("\uFE0F","").replaceAll("\\.+$","").toLowerCase(Locale.ROOT);boolean v=r.matcher(n).find();if(v!=q){ruim++;o.println("ERRADO "+l);}}o.println("erros "+ruim);}}
