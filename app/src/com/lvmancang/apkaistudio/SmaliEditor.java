package com.lvmancang.apkaistudio;
import java.util.*;
import java.util.regex.*;
/** v6.4.0 Smali 编辑器纯逻辑（无 Android 依赖）：解析索引/跳转目标/
 * 高亮 token 分类/编辑基本校验/搜索替换预览。校验是基本校验，
 * 不等于 smali 汇编器全量校验，通过也不得报「一定可汇编」。 */
public final class SmaliEditor{
 private SmaliEditor(){}
 public static final class Field{
  public final String name,type,access;public final int line;
  Field(String n,String t,String a,int l){name=n;type=t;access=a;line=l;}
  public String toString(){return access+" "+name+":"+type+" @"+line;}
 }
 public static final class Method{
  public final String name,descriptor,access;public final int startLine;
  public int endLine=-1,registers=-1,locals=-1;
  public final List<String> labels=new ArrayList<String>();
  Method(String n,String d,String a,int l){name=n;descriptor=d;access=a;startLine=l;}
  public String signature(){return name+descriptor;}
  /** 参数个数（按描述符粗算，long/double 占 2 寄存器不在此计）。 */
  /** 参数寄存器槽数：long/double 占 2 槽（p 越界判定须用槽数而非个数）。 */
  public int paramSlots(){
   int l=descriptor.indexOf('('),r=descriptor.indexOf(')');
   if(l<0||r<0)return 0;int c=0,i=l+1;
   while(i<r){char ch=descriptor.charAt(i);
    if(ch=='L'){int semi=descriptor.indexOf(';',i);if(semi<0)break;i=semi+1;c++;}
    else if(ch=='['){i++;}
    else{i++;c+=(ch=='J'||ch=='D')?2:1;}}
   return c;
  }
  public int paramCount(){
   int l=descriptor.indexOf('('),r=descriptor.indexOf(')');
   if(l<0||r<0)return 0;int c=0,i=l+1;
   while(i<r){char ch=descriptor.charAt(i);
    if(ch=='L'){int semi=descriptor.indexOf(';',i);if(semi<0)break;i=semi+1;c++;}
    else if(ch=='['){i++;}
    else{i++;c++;}}
   return c;
  }
 }
 public static final class Doc{
  public String className="",superName="",source="";
  public final List<Field> fields=new ArrayList<Field>();
  public final List<Method> methods=new ArrayList<Method>();
  public final List<String> interfaces=new ArrayList<String>();
  /** 跳转目标：label -> 定义行号（全文件，含方法名限定键 method:label）。 */
  public final Map<String,Integer> jumpTargets=new LinkedHashMap<String,Integer>();
  public Method methodAt(int line){
   for(Method m:methods)if(line>=m.startLine&&(m.endLine<0||line<=m.endLine))return m;
   return null;
  }
  public String report(){
   return "类="+(className.isEmpty()?"(未声明)":className)+" 父类="+(superName.isEmpty()?"(未声明)":superName)
    +" 字段="+fields.size()+" 方法="+methods.size()+" 接口="+interfaces.size()+" 跳转标签="+jumpTargets.size();
  }
 }
 private static final Pattern CLASS_P=Pattern.compile("^\\.class\\s+(.*?)\\s*(L[^;\\s]+;)\\s*$");
 private static final Pattern SUPER_P=Pattern.compile("^\\.super\\s+(L[^;\\s]+;)\\s*$");
 private static final Pattern IFACE_P=Pattern.compile("^\\.implements\\s+(L[^;\\s]+;)\\s*$");
 private static final Pattern SOURCE_P=Pattern.compile("^\\.source\\s+\"([^\"]*)\"");
 private static final Pattern FIELD_P=Pattern.compile("^\\.field\\s+(.*?)\\s*([^\\s:=]+):([^\\s=]+)(\\s*=.*)?$");
 private static final Pattern METHOD_P=Pattern.compile("^\\.method\\s+(.*?)\\s*([^\\s(]+)(\\([^)]*\\).*)$");
 private static final Pattern LABEL_P=Pattern.compile("^:([A-Za-z0-9_.$]+)\\s*$");
 public static Doc parse(String text){
  Doc d=new Doc();if(text==null)return d;
  String[] lines=text.split("\n",-1);Method cur=null;boolean inPayload=false;
  for(int i=0;i<lines.length;i++){
   String line=stripComment(lines[i]).trim();int ln=i+1;Matcher m;
   if(line.isEmpty())continue;
   if((m=CLASS_P.matcher(line)).matches()){d.className=m.group(2);}
   else if((m=SUPER_P.matcher(line)).matches()){d.superName=m.group(1);}
   else if((m=IFACE_P.matcher(line)).matches()){d.interfaces.add(m.group(1));}
   else if((m=SOURCE_P.matcher(line)).find()){d.source=m.group(1);}
   else if((m=FIELD_P.matcher(line)).matches()&&cur==null){
    d.fields.add(new Field(m.group(2),m.group(3),m.group(1).trim(),ln));}
   else if((m=METHOD_P.matcher(line)).matches()){
    cur=new Method(m.group(2),m.group(3).trim(),m.group(1).trim(),ln);d.methods.add(cur);}
   else if(line.equals(".end method")){if(cur!=null){cur.endLine=ln;cur=null;}inPayload=false;}
   else if(line.startsWith(".packed-switch")||line.startsWith(".sparse-switch")||line.startsWith(".array-data")){inPayload=true;}
   else if(line.startsWith(".end ")){inPayload=false;}
   else if(cur!=null&&line.startsWith(".registers")){
    cur.registers=parseTailInt(line);}
   else if(cur!=null&&line.startsWith(".locals")){
    cur.locals=parseTailInt(line);}
   else if((m=LABEL_P.matcher(line)).matches()&&!inPayload){
    d.jumpTargets.put(m.group(1),ln);
    if(cur!=null){cur.labels.add(m.group(1));d.jumpTargets.put(cur.signature()+"@"+cur.startLine+":"+m.group(1),ln);}
   }
  }
  return d;
 }
 private static int parseTailInt(String line){
  String[] p=line.trim().split("\\s+");
  try{return Integer.parseInt(p[p.length-1]);}catch(Exception e){return -1;}
 }
 static String stripComment(String line){
  boolean inStr=false;
  for(int i=0;i<line.length();i++){char c=line.charAt(i);
   if(c=='"'&&(i==0||line.charAt(i-1)!='\\'))inStr=!inStr;
   if(c=='#'&&!inStr)return line.substring(0,i);}
  return line;
 }
 // ---------- 高亮 token ----------
 public enum TokenType{DIRECTIVE,OPCODE,REGISTER,LABEL,STRING,NUMBER,TYPE,COMMENT,PLAIN}
 public static final class Token{
  public final TokenType type;public final String text;public final int start;
  Token(TokenType t,String s,int st){type=t;text=s;start=st;}
  public String toString(){return type+":"+text+"@"+start;}
 }
 private static final Pattern TOKEN_P=Pattern.compile(
  "\"(?:\\\\.|[^\"\\\\])*\"|#[^\\n]*|:[A-Za-z0-9_.$]+|\\.[a-z]+(?:\\s+[a-z]+)?|[vp][0-9]+|L[A-Za-z0-9_/$]+;|-?0x[0-9a-fA-F]+|-?[0-9]+(?:\\.[0-9]+)?[fFdDlL]?|[A-Za-z][A-Za-z0-9_/-]*|\\S");
 public static List<Token> highlight(String line){
  List<Token> out=new ArrayList<Token>();if(line==null)return out;
  Matcher m=TOKEN_P.matcher(line);boolean firstWord=true;
  while(m.find()){
   String s=m.group();TokenType t;
   if(s.startsWith("\""))t=TokenType.STRING;
   else if(s.startsWith("#"))t=TokenType.COMMENT;
   else if(s.startsWith(":"))t=TokenType.LABEL;
   else if(s.startsWith("."))t=TokenType.DIRECTIVE;
   else if(s.matches("[vp][0-9]+"))t=TokenType.REGISTER;
   else if(s.startsWith("L")&&s.endsWith(";"))t=TokenType.TYPE;
   else if(s.matches("-?(0x[0-9a-fA-F]+|[0-9]+(\\.[0-9]+)?[fFdDlL]?)"))t=TokenType.NUMBER;
   else if(firstWord&&isOpcode(s))t=TokenType.OPCODE;
   else t=TokenType.PLAIN;
   if(s.matches("[A-Za-z][A-Za-z0-9_/-]*"))firstWord=false;
   out.add(new Token(t,s,m.start()));
  }
  return out;
 }
 private static final Set<String> OPCODES=new HashSet<String>(Arrays.asList(
  "nop","move","move/from16","move/16","move-wide","move-wide/from16","move-wide/16",
  "move-object","move-object/from16","move-object/16","move-result","move-result-wide",
  "move-result-object","move-exception","return-void","return","return-wide","return-object",
  "const/4","const/16","const","const/high16","const-wide/16","const-wide/32","const-wide",
  "const-wide/high16","const-string","const-string/jumbo","const-class","monitor-enter",
  "monitor-exit","check-cast","instance-of","array-length","new-instance","new-array",
  "filled-new-array","filled-new-array/range","fill-array-data","throw","goto","goto/16",
  "goto/32","packed-switch","sparse-switch","cmpl-float","cmpg-float","cmpl-double",
  "cmpg-double","cmp-long","if-eq","if-ne","if-lt","if-ge","if-gt","if-le","if-eqz","if-nez",
  "if-ltz","if-gez","if-gtz","if-lez","aget","aget-wide","aget-object","aget-boolean",
  "aget-byte","aget-char","aget-short","aput","aput-wide","aput-object","aput-boolean",
  "aput-byte","aput-char","aput-short","iget","iget-wide","iget-object","iget-boolean",
  "iget-byte","iget-char","iget-short","iput","iput-wide","iput-object","iput-boolean",
  "iput-byte","iput-char","iput-short","sget","sget-wide","sget-object","sget-boolean",
  "sget-byte","sget-char","sget-short","sput","sput-wide","sput-object","sput-boolean",
  "sput-byte","sput-char","sput-short","invoke-virtual","invoke-super","invoke-direct",
  "invoke-static","invoke-interface","invoke-virtual/range","invoke-super/range",
  "invoke-direct/range","invoke-static/range","invoke-interface/range","neg-int","not-int",
  "neg-long","not-long","neg-float","neg-double","int-to-long","int-to-float","int-to-double",
  "long-to-int","long-to-float","long-to-double","float-to-int","float-to-long",
  "float-to-double","double-to-int","double-to-long","double-to-float","int-to-byte",
  "int-to-char","int-to-short","add-int","sub-int","mul-int","div-int","rem-int","and-int",
  "or-int","xor-int","shl-int","shr-int","ushr-int","add-long","sub-long","mul-long",
  "div-long","rem-long","and-long","or-long","xor-long","shl-long","shr-long","ushr-long",
  "add-float","sub-float","mul-float","div-float","rem-float","add-double","sub-double",
  "mul-double","div-double","rem-double","add-int/2addr","sub-int/2addr","mul-int/2addr",
  "div-int/2addr","rem-int/2addr","and-int/2addr","or-int/2addr","xor-int/2addr",
  "shl-int/2addr","shr-int/2addr","ushr-int/2addr","add-long/2addr","sub-long/2addr",
  "mul-long/2addr","div-long/2addr","rem-long/2addr","and-long/2addr","or-long/2addr",
  "xor-long/2addr","shl-long/2addr","shr-long/2addr","ushr-long/2addr","add-float/2addr",
  "sub-float/2addr","mul-float/2addr","div-float/2addr","rem-float/2addr","add-double/2addr",
  "sub-double/2addr","mul-double/2addr","div-double/2addr","rem-double/2addr",
  "add-int/lit16","rsub-int","mul-int/lit16","div-int/lit16","rem-int/lit16","and-int/lit16",
  "or-int/lit16","xor-int/lit16","add-int/lit8","rsub-int/lit8","mul-int/lit8","div-int/lit8",
  "rem-int/lit8","and-int/lit8","or-int/lit8","xor-int/lit8","shl-int/lit8","shr-int/lit8",
  "ushr-int/lit8"));
 public static boolean isOpcode(String s){return s!=null&&OPCODES.contains(s);}
 private static final Set<String> DIRECTIVES=new HashSet<String>(Arrays.asList(
  ".class",".super",".implements",".source",".field",".method",".end",".registers",
  ".locals",".param",".prologue",".line",".local",".annotation",".subannotation",
  ".enum",".array-data",".packed-switch",".sparse-switch",".catch",".catchall",
  ".restart",".epilogue",".incomplete"));
 // ---------- 编辑校验 ----------
 public static final class Issue{
  public final int line;public final String message;
  Issue(int l,String m){line=l;message=m;}
  public String toString(){return "行"+line+": "+message;}
 }
 /** 基本校验：类声明/方法配平/标签定义与引用/重复标签/寄存器越界/未知指令。 */
 public static List<Issue> validate(String text){
  List<Issue> out=new ArrayList<Issue>();
  if(text==null||text.trim().isEmpty()){out.add(new Issue(0,"内容为空"));return out;}
  Doc d=parse(text);
  if(d.className.isEmpty())out.add(new Issue(0,"缺 .class 声明"));
  String[] lines=text.split("\n",-1);
  Method cur=null;Set<String> labelsInMethod=new HashSet<String>();
  List<Object[]> refs=new ArrayList<Object[]>(); // {line,label,methodKey}
  boolean inPayload=false;
  for(int i=0;i<lines.length;i++){
   String line=stripComment(lines[i]).trim();int ln=i+1;if(line.isEmpty())continue;
   Matcher lm=LABEL_P.matcher(line);
   if(line.startsWith(".method")){
    if(cur!=null)out.add(new Issue(ln,".method 未配平：上一方法 "+cur.name+" 未 .end method"));
    cur=null;for(Method mm:d.methods)if(mm.startLine==ln)cur=mm;
    labelsInMethod=new HashSet<String>();inPayload=false;continue;
   }
   if(line.equals(".end method")){
    if(cur==null)out.add(new Issue(ln,".end method 无对应 .method"));
    cur=null;continue;
   }
   if(lm.matches()&&inPayload){
    if(cur!=null)refs.add(new Object[]{ln,lm.group(1),cur.signature()+"@"+cur.startLine});
    continue;
   }
   if(lm.matches()){
    if(cur==null)out.add(new Issue(ln,"标签 :"+lm.group(1)+" 在方法外"));
    else if(!labelsInMethod.add(lm.group(1)))
     out.add(new Issue(ln,"方法 "+cur.name+" 内标签重复 :"+lm.group(1)));
    continue;
   }
   if(line.startsWith(".")){
    String dir=line.split("\\s+")[0];
    if(dir.equals(".packed-switch")||dir.equals(".sparse-switch")||dir.equals(".array-data"))inPayload=true;
    if(dir.equals(".end"))inPayload=false;
    if((dir.equals(".catch")||dir.equals(".catchall"))&&cur!=null){
     Matcher cm=Pattern.compile("\\{[^}]*\\}\\s*(:[A-Za-z0-9_.$]+)").matcher(line);
     Matcher tm=Pattern.compile("\\{\\s*:([A-Za-z0-9_.$]+)\\s*\\.\\.\\s*:([A-Za-z0-9_.$]+)\\s*\\}").matcher(line);
     if(tm.find()){refs.add(new Object[]{ln,tm.group(1),cur.signature()+"@"+cur.startLine});refs.add(new Object[]{ln,tm.group(2),cur.signature()+"@"+cur.startLine});}
     if(cm.find())refs.add(new Object[]{ln,cm.group(1).substring(1),cur.signature()+"@"+cur.startLine});
     else out.add(new Issue(ln,dir+" 缺处理标签 :label"));
    }
    if(!DIRECTIVES.contains(dir))out.add(new Issue(ln,"未知指令/伪指令 "+dir));
    if((dir.equals(".registers")||dir.equals(".locals"))&&cur!=null){
     int n=parseTailInt(line);
     if(n<0||n>65535)out.add(new Issue(ln,dir+" 数值非法："+line));
    }
    continue;
   }
   // payload 数据行（switch 跳转表/array-data 数值）不是指令，只收标签引用
   if(inPayload||line.matches("^-?(0x[0-9a-fA-F]+|[0-9]+)\\s*->\\s*:[A-Za-z0-9_.$]+$")){
    if(cur!=null){Matcher pm2=Pattern.compile("->\\s*:([A-Za-z0-9_.$]+)").matcher(line);
     while(pm2.find())refs.add(new Object[]{ln,pm2.group(1),cur.signature()+"@"+cur.startLine});}
    continue;
   }
   // 普通指令行
   String op=line.split("[\\s,{]")[0];
   if(cur==null){out.add(new Issue(ln,"指令在方法外："+op));continue;}
   if(!isOpcode(op))out.add(new Issue(ln,"未知指令 "+op+"（基本校验未收录或拼写错误）"));
   // 跳转/switch/catch 标签引用
   // 负向后顾排除字段引用 ->count:I 的类型冒号，只认独立 :label
   String noStr=line.replaceAll("\"(?:\\\\.|[^\"\\\\])*\"","\"\"");
   Matcher rm=Pattern.compile("(?<![A-Za-z0-9_]):([A-Za-z0-9_.$]+)").matcher(noStr);
   while(rm.find())refs.add(new Object[]{ln,rm.group(1),cur.signature()+"@"+cur.startLine});
   // 寄存器越界：.registers N 时 v 须 <N；.locals N 时 v 须 <N（p 另计参数）
   int limit=cur.registers>=0?cur.registers:(cur.locals>=0?cur.locals:-1);
   if(limit>=0){
    Matcher vm=Pattern.compile("\\bv([0-9]+)\\b").matcher(line);
    while(vm.find()){int v=Integer.parseInt(vm.group(1));
     if(v>=limit)out.add(new Issue(ln,"寄存器 v"+v+" 越界（"+(cur.registers>=0?".registers":".locals")+"="+limit+"）"));}
    Matcher pm=Pattern.compile("\\bp([0-9]+)\\b").matcher(line);
    int pLimit=cur.paramSlots()+(cur.access.contains("static")?0:1);
    while(pm.find()){int p=Integer.parseInt(pm.group(1));
     if(p>=Math.max(pLimit,1)&&pLimit>0)out.add(new Issue(ln,"参数寄存器 p"+p+" 越界（参数含 this 共 "+pLimit+"）"));}
   }
  }
  if(cur!=null)out.add(new Issue(cur.startLine,"方法 "+cur.name+" 缺 .end method"));
  for(Object[] r:refs){
   String key=r[2]+":"+r[1];
   if(!d.jumpTargets.containsKey(key))
    out.add(new Issue((Integer)r[0],"跳转目标未定义 :"+r[1]+"（方法 "+r[2]+" 内）"));
  }
  Collections.sort(out,new Comparator<Issue>(){public int compare(Issue a,Issue b){return a.line-b.line;}});
  return out;
 }
 public static String validateReport(String text){
  List<Issue> v=validate(text);
  if(v.isEmpty())return "OK: 基本校验通过（类/方法配平/标签/寄存器/指令）；不等于汇编器全量校验，不得报一定可汇编";
  StringBuilder b=new StringBuilder("ERROR: 基本校验 "+v.size()+" 处问题：");
  for(Issue i:v)b.append('\n').append(i);
  return b.toString();
 }
 // ---------- 搜索替换预览 ----------
 public static final class ReplacePreview{
  public final int count;public final List<Integer> lines;public final String newText,error;
  ReplacePreview(int c,List<Integer> l,String t,String e){count=c;lines=l;newText=t;error=e;}
  public String report(){
   if(error!=null)return "ERROR: "+error;
   return "预览（未落盘）：命中 "+count+" 处，行 "+lines+"；确认后才可写入";
  }
 }
 /** 只预览不落盘；regex=false 字面替换，true 正则（$ 组引用可用）。 */
 public static ReplacePreview previewReplace(String text,String find,String replacement,boolean regex){
  if(text==null)return new ReplacePreview(0,Collections.<Integer>emptyList(),null,"原文为空");
  if(find==null||find.isEmpty())return new ReplacePreview(0,Collections.<Integer>emptyList(),null,"查找串为空，拒绝全量替换");
  if(replacement==null)replacement="";
  Pattern p;
  try{p=Pattern.compile(regex?find:Pattern.quote(find));}
  catch(PatternSyntaxException e){return new ReplacePreview(0,Collections.<Integer>emptyList(),null,"正则非法："+e.getDescription());}
  Matcher m=p.matcher(text);int count=0;List<Integer> lines=new ArrayList<Integer>();
  StringBuffer sb=new StringBuffer();
  while(m.find()){
   count++;
   int ln=1;for(int i=0;i<m.start();i++)if(text.charAt(i)=='\n')ln++;
   if(lines.isEmpty()||lines.get(lines.size()-1)!=ln)lines.add(ln);
   try{m.appendReplacement(sb,regex?replacement:Matcher.quoteReplacement(replacement));}
   catch(Exception e){return new ReplacePreview(0,Collections.<Integer>emptyList(),null,"替换串非法："+e.getMessage());}
  }
  m.appendTail(sb);
  return new ReplacePreview(count,lines,sb.toString(),null);
 }
}
