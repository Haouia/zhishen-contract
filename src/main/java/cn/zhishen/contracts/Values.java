package cn.zhishen.contracts;

import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

public final class Values {
    private Values() {}
    public static long num(Object n) { return ((Number)n).longValue(); }
    public static long id(Object n) {
        if (!(n instanceof Byte || n instanceof Short || n instanceof Integer || n instanceof Long) || num(n)<1)
            throw new ApiException(400,"编号必须为正整数");
        return num(n);
    }
    public static String text(Map<String,Object> data,String key,int max,boolean required) {
        Object v=data.getOrDefault(key, "");
        if (!(v instanceof String s) || s.codePointCount(0,s.length())>max) throw new ApiException(400,key+" 格式错误或超长");
        scalar(s); s=s.strip();
        if(required && s.isEmpty()) throw new ApiException(400,"请填写 "+key);
        return s;
    }
    public static void scalar(String s) {
        for(int i=0;i<s.length();i++) {
            char c=s.charAt(i);
            if(Character.isHighSurrogate(c)) { if(i+1>=s.length() || !Character.isLowSurrogate(s.charAt(++i))) throw new ApiException(400,"非法 Unicode 字符"); }
            else if(Character.isLowSurrogate(c)) throw new ApiException(400,"非法 Unicode 字符");
        }
    }
    public static String choice(Map<String,Object> d,String key,String...allowed) {
        String s=text(d,key,128,true); if(!List.of(allowed).contains(s)) throw new ApiException(400,key+" 取值不支持");return s;
    }
    public static boolean bool(Map<String,Object>d,String key) { if(!(d.get(key) instanceof Boolean b)) throw new ApiException(400,key+" 必须为布尔值");return b; }
    public static Map<String,Object> ok() { return Map.of("ok",true); }
    public static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    public static String sha(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes(s))); } catch(Exception e){throw new IllegalStateException(e);}
    }
    public static String token() { byte[] b=new byte[32];new SecureRandom().nextBytes(b);return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }
    public static String password(String s) { byte[] salt=new byte[16];new SecureRandom().nextBytes(salt);return hash(s,HexFormat.of().formatHex(salt)); }
    private static String hash(String s,String salt) {
        PBEKeySpec spec=new PBEKeySpec(s.toCharArray(),HexFormat.of().parseHex(salt),600000,256);
        try {return salt+"$"+HexFormat.of().formatHex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());}
        catch(Exception e){throw new IllegalStateException(e);} finally {spec.clearPassword();}
    }
    public static boolean checkPassword(String s,String stored) { return MessageDigest.isEqual(bytes(hash(s,stored.split("\\$")[0])),bytes(stored)); }
    public static void strongPassword(String s) { if(s.length()<10 || !s.matches("(?s).*[A-Za-z].*") || !s.matches("(?s).*\\d.*")) throw new ApiException(400,"密码至少10位，包含字母和数字"); }
    public static Map<String,Object> publicUser(Map<String,Object> user) { var result=new LinkedHashMap<String,Object>();for(String k:List.of("id","username","name","role","active"))result.put(k,user.get(k));return result; }
}
