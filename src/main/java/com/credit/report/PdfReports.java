package com.credit.report;
import com.credit.support.Support;
import java.awt.Color;
import java.io.*;
import java.util.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.commonmark.node.*;
import org.commonmark.ext.gfm.tables.*;

/** On-demand, read-only PDF export of existing Markdown. No model, browser, or network access. */
public final class PdfReports implements AutoCloseable {
    public static final float MARGIN=42, BOTTOM=48;
    public static final Color INK=new Color(35,51,78), MUTED=new Color(104,121,146), LINE=new Color(217,224,235);
    public final PDDocument document=new PDDocument();
    public final PDType0Font font;
    public final String company;
    public PDPage page;
    public PDPageContentStream out;
    public float y;
    public String section="";
    public PdfReports(String company)throws IOException {
        this.company=company;
        try(var stream=Objects.requireNonNull(PdfReports.class.getResourceAsStream("/fonts/CreditReportSans-Regular.ttf"),"缺少PDF中文字体")) {
            font=PDType0Font.load(document,stream,true);
        }
        document.getDocumentInformation().setTitle(company+" - 企业尽调分析报告");
        document.getDocumentInformation().setCreator("企业尽调风控引擎 / Java PDF export");
    }
    public static byte[] render(Support.Request request,Map<String,String> reports)throws IOException {
        try(var pdf=new PdfReports(request.name())) {
            for(var node:Support.NODES)if(reports.containsKey(node.key())) {
                pdf.section=node.label();pdf.newPage();
                pdf.paragraph(node.label(),18,0,INK,8);
                pdf.paragraph(request.name()+"  |  "+request.period()+"年度  |  "+request.scenario(),9,0,MUTED,14);
                pdf.blocks(Reports.PARSER.parse(reports.get(node.key())),0);
            }
            if(pdf.document.getNumberOfPages()==0)throw new IOException("尚无可导出的报告");
            pdf.out.close();pdf.out=null;
            for(int i=0;i<pdf.document.getNumberOfPages();i++) {
                var page=pdf.document.getPage(i);
                try(var footer=new PDPageContentStream(pdf.document,page,PDPageContentStream.AppendMode.APPEND,true,true)) {
                    footer.setNonStrokingColor(MUTED);footer.beginText();footer.setFont(pdf.font,8);
                    footer.newLineAtOffset(MARGIN,27);footer.showText(pdf.safe("调查结果仅供参考，不替代授信审批。"));footer.endText();
                    footer.beginText();footer.setFont(pdf.font,8);footer.newLineAtOffset(page.getMediaBox().getWidth()-MARGIN-64,27);
                    footer.showText((i+1)+" / "+pdf.document.getNumberOfPages());footer.endText();
                }
            }
            var bytes=new ByteArrayOutputStream();pdf.document.save(bytes);return bytes.toByteArray();
        }
    }
    public void newPage()throws IOException {
        if(out!=null)out.close();
        page=new PDPage(PDRectangle.A4);document.addPage(page);out=new PDPageContentStream(document,page);y=page.getMediaBox().getHeight()-MARGIN;
        out.setStrokingColor(LINE);out.setLineWidth(.5f);out.moveTo(MARGIN,y-15);out.lineTo(width()+MARGIN,y-15);out.stroke();
        text(section,8,MARGIN,y-7,MUTED);y-=34;
    }
    public float width(){return page.getMediaBox().getWidth()-2*MARGIN;}
    public void ensure(float height)throws IOException {if(y-height<BOTTOM)newPage();}
    public String safe(String value)throws IOException {
        var result=new StringBuilder();
        for(int cp:value.codePoints().toArray()) {
            if(cp==0xFE0F||cp==0xFE0E||Character.getType(cp)==Character.FORMAT)continue;
            if(cp=='\n'||cp=='\r'||cp=='\t'){result.append(cp=='\t'?' ':'\n');continue;}
            if(Character.isISOControl(cp))continue;
            String ch=new String(Character.toChars(cp));
            try{font.getStringWidth(ch);result.append(ch);}
            catch(IllegalArgumentException absent){result.append(cp==0x26A0?"[警示]":String.format("[U+%04X]",cp));}
        }
        return result.toString();
    }
    public List<String> wrap(String value,float size,float max)throws IOException {
        var lines=new ArrayList<String>();var current=new StringBuilder();float length=0;
        for(int cp:safe(value).codePoints().toArray()) {
            if(cp=='\n'){lines.add(current.toString());current.setLength(0);length=0;continue;}
            String ch=new String(Character.toChars(cp));float w=font.getStringWidth(ch)*size/1000;
            if(length+w>max&&current.length()>0){lines.add(current.toString());current.setLength(0);length=0;}
            current.append(ch);length+=w;
        }
        if(current.length()>0||lines.isEmpty())lines.add(current.toString());return lines;
    }
    public void text(String value,float size,float x,float baseline,Color color)throws IOException {
        out.setNonStrokingColor(color);out.beginText();out.setFont(font,size);out.newLineAtOffset(x,baseline);out.showText(value);out.endText();
    }
    public void paragraph(String value,float size,int depth,Color color,float after)throws IOException {
        float indent=Math.min(depth,5)*12,leading=size*1.6f;
        for(String line:wrap(value,size,width()-indent)){ensure(leading);text(line,size,MARGIN+indent,y-size,color);y-=leading;}
        y-=after;
    }
    public String inline(Node parent) {
        if(parent instanceof Text n)return n.getLiteral();
        if(parent instanceof Code n)return n.getLiteral();
        if(parent instanceof SoftLineBreak||parent instanceof HardLineBreak)return "\n";
        if(parent instanceof HtmlInline n)return n.getLiteral().matches("(?i)<br\\s*/?>")?"\n":"";
        var text=new StringBuilder();for(Node n=parent.getFirstChild();n!=null;n=n.getNext())text.append(inline(n));
        if(parent instanceof Link link&&!link.getDestination().equals(text.toString()))text.append(" (").append(link.getDestination()).append(')');
        return text.toString();
    }
    public static int listStart(OrderedList list){return list.getMarkerStartNumber()==null?1:list.getMarkerStartNumber();}
    public void blocks(Node parent,int depth)throws IOException {
        for(Node node=parent.getFirstChild();node!=null;node=node.getNext()) {
            if(node instanceof TableBlock table){table(table);continue;}
            if(node instanceof Heading heading){ensure(48);y-=5;paragraph(inline(node),heading.getLevel()<=2?14:11.5f,depth,INK,7);continue;}
            if(node instanceof Paragraph){String value=inline(node);paragraph(value,10,depth,Support.has("红线预警|红线警示",value)?new Color(177,58,47):INK,6);continue;}
            if(node instanceof BulletList||node instanceof OrderedList){
                int index=node instanceof OrderedList ordered?listStart(ordered):0;
                for(Node item=node.getFirstChild();item!=null;item=item.getNext()) {
                    String prefix=node instanceof OrderedList?(index++)+". ":"- ";
                    Node first=item.getFirstChild();
                    if(first instanceof Paragraph){paragraph(prefix+inline(first),10,depth+1,INK,4);
                        for(Node child=first.getNext();child!=null;child=child.getNext())blocksOne(child,depth+1);
                    }else blocks(item,depth+1);
                }continue;
            }
            if(node instanceof BlockQuote){String value=inline(node);if(Support.has("红线预警|红线警示|暂停授信",value))paragraph(value,10,depth+1,new Color(177,58,47),6);else blocks(node,depth+1);continue;}
            if(node instanceof FencedCodeBlock code){paragraph(code.getLiteral(),8.5f,depth+1,MUTED,7);continue;}
            if(node instanceof IndentedCodeBlock code){paragraph(code.getLiteral(),8.5f,depth+1,MUTED,7);continue;}
            if(node instanceof ThematicBreak){ensure(12);out.setStrokingColor(LINE);out.moveTo(MARGIN,y-4);out.lineTo(MARGIN+width(),y-4);out.stroke();y-=14;continue;}
            if(node instanceof HtmlBlock html){paragraph(html.getLiteral().replaceAll("(?is)<br\\s*/?>","\n").replaceAll("(?s)<[^>]*>",""),10,depth,INK,6);continue;}
            blocks(node,depth);
        }
    }
    public void blocksOne(Node node,int depth)throws IOException {
        // Render nested lists without detaching or changing the parsed report tree.
        if(node instanceof BulletList||node instanceof OrderedList) {
            int i=node instanceof OrderedList ordered?listStart(ordered):0;
            for(Node item=node.getFirstChild();item!=null;item=item.getNext()){
                paragraph((node instanceof OrderedList?(i++)+". ":"- ")+inline(item),10,depth+1,INK,4);
            }
        }else if(node instanceof Paragraph)paragraph(inline(node),10,depth,INK,6);
        else blocks(node,depth);
    }
    public void table(TableBlock table)throws IOException {
        var rows=new ArrayList<List<String>>();
        for(Node group=table.getFirstChild();group!=null;group=group.getNext())for(Node row=group.getFirstChild();row!=null;row=row.getNext()){
            var cells=new ArrayList<String>();for(Node cell=row.getFirstChild();cell!=null;cell=cell.getNext())cells.add(inline(cell));rows.add(cells);
        }
        if(rows.isEmpty())return;
        int count=rows.stream().mapToInt(List::size).max().orElse(1);float size=count>7?7.5f:8.5f;
        float[] widths=new float[count];for(int c=0;c<count;c++)widths[c]=width()*(c==0&&count>2?1.5f:1)/(count+(count>2?.5f:0));
        var header=cellLines(rows.get(0),widths,size);
        int headerLines=header.stream().mapToInt(List::size).max().orElse(1);
        // A pathological header is printed as a normal block rather than clipped or repeated forever.
        if(headerLines*size*1.45f>250){for(var row:rows)paragraph(String.join(" | ",row),size,0,INK,5);return;}
        ensure(headerLines*size*1.45f+40);drawRow(header,widths,0,headerLines,size,true);
        for(int r=1;r<rows.size();r++) {
            var cells=cellLines(rows.get(r),widths,size);int total=cells.stream().mapToInt(List::size).max().orElse(1),offset=0;
            while(offset<total) {
                int available=(int)((y-BOTTOM-10)/(size*1.45f));
                if(available<1){newPage();drawRow(header,widths,0,headerLines,size,true);continue;}
                int lines=Math.min(total-offset,available);drawRow(cells,widths,offset,lines,size,false);offset+=lines;
                if(offset<total){newPage();drawRow(header,widths,0,headerLines,size,true);}
            }
        }
        y-=10;
    }
    public List<List<String>> cellLines(List<String> cells,float[] widths,float size)throws IOException {
        var lines=new ArrayList<List<String>>();for(int c=0;c<widths.length;c++)lines.add(wrap(c<cells.size()?cells.get(c):"",size,widths[c]-10));return lines;
    }
    public void drawRow(List<List<String>> cells,float[] widths,int offset,int lines,float size,boolean header)throws IOException {
        float height=lines*size*1.45f+10,x=MARGIN;
        for(int c=0;c<widths.length;c++) {
            if(header){out.setNonStrokingColor(new Color(240,244,251));out.addRect(x,y-height,widths[c],height);out.fill();}
            out.setStrokingColor(LINE);out.setLineWidth(.4f);out.addRect(x,y-height,widths[c],height);out.stroke();
            for(int line=0;line<lines;line++)if(offset+line<cells.get(c).size())text(cells.get(c).get(offset+line),size,x+5,y-5-size-line*size*1.45f,INK);
            x+=widths[c];
        }y-=height;
    }
    public void close()throws IOException {try{if(out!=null)out.close();}finally{document.close();}}
}
