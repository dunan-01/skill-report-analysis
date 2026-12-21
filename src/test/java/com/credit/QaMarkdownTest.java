package com.credit;
import com.credit.library.QaMarkdown;

public class QaMarkdownTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    public static void main(String[]args){
        String html=QaMarkdown.render("### 📋 缺失调查材料清单\n\n1. **经营真实性材料** [1]\n   - 银行流水\n   - 征信报告\n\n> 资料不足，待核实\n\n---\n\n`running`\n\n| 材料 | 状态 |\n| --- | --- |\n| 现场照片 | 未提供 |\n");
        check(html.contains("<h3>📋 缺失调查材料清单</h3>"),"real heading without literal hashes");
        check(html.contains("<strong>经营真实性材料</strong>")&&!html.contains("**"),"bold without literal asterisks");
        check(html.contains("<ol>")&&html.contains("<ul>")&&html.contains("<li>"),"nested lists");
        check(html.contains("[1]"),"citation markers preserved");
        check(html.contains("<blockquote>")&&html.contains("<hr"),"quotes and separators");
        check(html.contains("<code>running</code>")&&html.contains("<table>"),"code and tables");
        String unsafe=QaMarkdown.render("<script>alert(1)</script>\n\n<img src=x onerror=alert(2)>\n\n[危险链接](javascript:alert)\n\n![图片说明](https://example.invalid/track.png)");
        check(!unsafe.contains("<script>")&&!unsafe.contains("<img"),"model HTML cannot execute or load an image");
        check(unsafe.contains("&lt;script&gt;")&&unsafe.contains("&lt;img"),"raw HTML displayed as text");
        check(!unsafe.contains("href=")&&!unsafe.contains("https://example.invalid"),"Markdown links and images cannot make external requests");
        check(unsafe.contains("危险链接")&&unsafe.contains("图片说明"),"link labels and image alt text retained");
        System.out.println("PASS "+checks+" safe Q&A Markdown rendering assertions");
    }
}
