package com.swarnakhata.loan.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * E-mails the owner whenever money-related records change (new customer / item, edits with a reason,
 * review and approval, settlement, deleted item record). The e-mail goes to ADMIN_NOTIFY_EMAIL (several
 * addresses may be separated by commas) and always reads: "Hi Arun," ... tables ... "Best Regards, Swarna Khata Team".
 * Details are tables; changes are old / new tables. Sending happens in the background and can never make the
 * user's action fail; when e-mail is not set up nothing is sent. Never put Aadhaar numbers or passwords in here.
 */
@Service
public class OwnerNotifier {

    private static final Logger log = LoggerFactory.getLogger(OwnerNotifier.class);

    private final MailService mail;
    private final List<String> recipients;
    private final ExecutorService background = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "owner-notifier");
        t.setDaemon(true);
        return t;
    });

    public OwnerNotifier(MailService mail, @Value("${app.admin-notify-email:}") String notifyEmails) {
        this.mail = mail;
        this.recipients = Arrays.stream((notifyEmails == null ? "" : notifyEmails).split("[,;]"))
                .map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    /** Queues one e-mail per recipient; returns at once. */
    public void notifyOwner(String subject, Mail content) {
        if (recipients.isEmpty() || !mail.isConfigured()) return;
        String plain = content.plain();
        String html = content.html();
        background.execute(() -> {
            for (String to : recipients) {
                try {
                    mail.sendRich(to, "[Swarna Khata] " + subject, plain, html);
                } catch (Exception e) {
                    log.warn("Owner notification to {} failed: {}", to, e.getMessage());
                }
            }
        });
    }

    // ------------------------------------------------------------------ the message

    /** A message: a sentence, then tables. Build with Mail.intro(..).table(..).changes(..). */
    public static final class Mail {
        private final String intro;
        private final List<Object[]> blocks = new ArrayList<>();   // {title, header[], rows}

        private Mail(String intro) { this.intro = intro; }

        public static Mail intro(String text) { return new Mail(text); }

        /** A two-column table (Field / Details): pass label, value, label, value ... (empty values are shown as "-"). */
        public Mail table(String title, String... labelsAndValues) {
            List<String[]> rows = new ArrayList<>();
            for (int i = 0; i + 1 < labelsAndValues.length; i += 2) rows.add(new String[]{labelsAndValues[i], orDash(labelsAndValues[i + 1])});
            blocks.add(new Object[]{title, new String[]{"Field", "Details"}, rows});
            return this;
        }

        /** A Field / Old / New table made from texts like "Principal: Rs 10000 -> Rs 12000" (an arrow is "→" or "->"). */
        public Mail changes(String title, List<String> changeTexts) {
            if (changeTexts == null || changeTexts.isEmpty()) return this;
            blocks.add(new Object[]{title, new String[]{"Field", "Old", "New"}, parseChanges(changeTexts)});
            return this;
        }

        static List<String[]> parseChanges(List<String> texts) {
            List<String[]> rows = new ArrayList<>();
            for (String whole : texts) {
                for (String t : whole.split("; ")) {          // the customer part of an item edit joins several changes with "; "
                    String text = t.trim();
                    if (text.isEmpty()) continue;
                    int arrow = text.indexOf("\u2192") >= 0 ? text.indexOf("\u2192") : text.indexOf("->");
                    int arrowLen = text.startsWith("\u2192", arrow) ? 1 : 2;
                    int colon = text.indexOf(": ");
                    if (arrow < 0 || colon < 0 || colon > arrow) {
                        rows.add(new String[]{text, "-", "changed"});
                    } else {
                        rows.add(new String[]{text.substring(0, colon).trim(),
                                unquote(text.substring(colon + 2, arrow)), unquote(text.substring(arrow + arrowLen))});
                    }
                }
            }
            return rows;
        }

        private static String unquote(String v) {
            String t = v.trim();
            if (t.length() >= 2 && t.startsWith("'") && t.endsWith("'")) t = t.substring(1, t.length() - 1);
            return orDash(t.trim());
        }

        private static String orDash(String v) { return v == null || v.isBlank() ? "-" : v; }

        @SuppressWarnings("unchecked")
        public String plain() {
            StringBuilder sb = new StringBuilder("Hi Arun,\n\n").append(intro).append("\n");
            for (Object[] b : blocks) {
                String[] header = (String[]) b[1];
                List<String[]> rows = (List<String[]>) b[2];
                int[] width = new int[header.length];
                for (int c = 0; c < header.length; c++) {
                    width[c] = header[c].length();
                    for (String[] r : rows) width[c] = Math.max(width[c], r[c].length());
                }
                sb.append("\n").append(b[0]).append("\n");
                appendRow(sb, header, width);
                StringBuilder line = new StringBuilder();
                for (int c = 0; c < width.length; c++) line.append(c == 0 ? "" : "-+-").append("-".repeat(width[c]));
                sb.append(line).append("\n");
                for (String[] r : rows) appendRow(sb, r, width);
            }
            return sb.append("\nBest Regards,\nSwarna Khata Team\n").toString();
        }

        private static void appendRow(StringBuilder sb, String[] cells, int[] width) {
            for (int c = 0; c < cells.length; c++) {
                if (c > 0) sb.append(" | ");
                sb.append(cells[c]).append(" ".repeat(width[c] - cells[c].length()));
            }
            sb.append("\n");
        }

        @SuppressWarnings("unchecked")
        public String html() {
            StringBuilder sb = new StringBuilder("<div style=\"font-family:Arial,Helvetica,sans-serif;font-size:14px;color:#222\">");
            sb.append("<p>Hi Arun,</p><p>").append(esc(intro)).append("</p>");
            for (Object[] b : blocks) {
                String[] header = (String[]) b[1];
                sb.append("<p style=\"margin:16px 0 4px;font-weight:bold\">").append(esc(String.valueOf(b[0]))).append("</p>")
                        .append("<table style=\"border-collapse:collapse;min-width:380px\"><tr>");
                for (String h : header) {
                    sb.append("<th style=\"border:1px solid #bbb;background:#f1ede3;padding:6px 10px;text-align:left\">").append(esc(h)).append("</th>");
                }
                sb.append("</tr>");
                for (String[] r : (List<String[]>) b[2]) {
                    sb.append("<tr>");
                    for (int c = 0; c < r.length; c++) {
                        sb.append("<td style=\"border:1px solid #ccc;padding:6px 10px").append(c == 0 ? ";font-weight:bold" : "").append("\">")
                                .append(esc(r[c])).append("</td>");
                    }
                    sb.append("</tr>");
                }
                sb.append("</table>");
            }
            return sb.append("<p style=\"margin-top:20px\">Best Regards,<br/>Swarna Khata Team</p></div>").toString();
        }

        private static String esc(String v) {
            return v == null ? "" : v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
        }
    }
}
