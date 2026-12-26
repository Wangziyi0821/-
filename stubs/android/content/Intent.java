package android.content;

public class Intent {
    public Intent() {}
    public Intent(String action) {}
    public Intent setPackage(String packageName) { return this; }
    public Intent putExtra(String name, String value) { return this; }
    public String getAction() { return null; }
}
