package com.credit.library;
import com.credit.report.Reports;
import java.util.List;
import java.util.Set;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.renderer.NodeRenderer;
import org.commonmark.renderer.html.HtmlRenderer;

/** Presentation only. Raw HTML is escaped; links/images are text, never network requests. */
public final class QaMarkdown {
    private QaMarkdown() {}
    private static final HtmlRenderer HTML = HtmlRenderer.builder()
            .escapeHtml(true).sanitizeUrls(true)
            .extensions(List.of(TablesExtension.create(), StrikethroughExtension.create()))
            .nodeRendererFactory(context -> new NodeRenderer() {
                public Set<Class<? extends Node>> getNodeTypes() { return Set.of(Link.class, Image.class); }
                public void render(Node node) {
                    for (Node child=node.getFirstChild(); child!=null; child=child.getNext()) context.render(child);
                }
            }).build();

    public static String render(String answer) { return HTML.render(Reports.PARSER.parse(answer)); }
}
