package com.billing.pos;

import com.billing.admin.AdminService;
import com.billing.admin.dto.CompanyDetailsData;
import com.billing.pos.dto.PrintBillData;
import com.billing.pos.dto.PrintDispatchData;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import javax.print.Doc;
import javax.print.DocFlavor;
import javax.print.PrintService;
import javax.print.PrintServiceLookup;
import javax.print.SimpleDoc;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * ESC/POS thermal print — same conditions as the old JSP POSPrinter:
 * printer_name and print_type come from company_details.
 * print_type 2 = A4 browser preview; 1 = send raw bytes to the named printer.
 * If the configured printer is missing, save a TXT receipt instead.
 */
@Service
@RequiredArgsConstructor
public class PosPrinterService {

    private static final byte[] INIT = {0x1B, 0x40};
    private static final byte[] BOLD_ON = {0x1B, 0x45, 0x01};
    private static final byte[] BOLD_OFF = {0x1B, 0x45, 0x00};
    private static final byte[] ALIGN_CENTER = {0x1B, 0x61, 0x01};
    private static final byte[] ALIGN_LEFT = {0x1B, 0x61, 0x00};
    private static final byte[] FONT_NORMAL = {0x1B, 0x21, 0x00};
    private static final byte[] FONT_A = {0x1B, 0x4D, 0x00};
    private static final byte[] FEED_4_LINES = {0x1B, 0x64, 0x04};
    private static final byte[] CUT_PARTIAL = {0x1D, 0x56, 0x01};
    private static final byte[] CUT_FEED = {0x1D, 0x56, 0x41, 0x03};
    private static final int WIDTH_58 = 32;
    private static final int WIDTH_80 = 48;
    private static final DecimalFormat DF = new DecimalFormat("0.00");

    private final BillingReadService readService;
    private final AdminService adminService;

    public PrintDispatchData dispatch(String billNo) {
        CompanyDetailsData company = adminService.company();
        int printType = company.getPrintType() == null ? 1 : company.getPrintType();
        if (printType == 2) {
            PrintDispatchData data = new PrintDispatchData();
            data.setType("a4");
            data.setBillNo(billNo);
            data.setMessage("Opening A4 print preview");
            return data;
        }
        return printReceipt(billNo);
    }

    public PrintDispatchData printReceipt(String billNo) {
        PrintBillData bill = readService.printBill(billNo);
        int width = receiptWidth(bill.getPrinterName());
        PrintService service = findPrintService(bill.getPrinterName());
        if (service != null) {
            try {
                byte[] receipt = buildReceipt(bill, width);
                if (!sendRaw(service.getName(), receipt)) {
                    throw new RuntimeException("Could not send raw data to " + service.getName());
                }
                PrintDispatchData data = new PrintDispatchData();
                data.setType("printed");
                data.setBillNo(billNo);
                data.setMessage("Printed to: " + service.getName());
                return data;
            } catch (Exception ex) {
                throw new RuntimeException("Print error: " + (ex.getMessage() == null ? "Unknown error" : ex.getMessage()));
            }
        }
        try {
            String txtPath = writeTxt(bill, width);
            File file = new File(txtPath);
            PrintDispatchData data = new PrintDispatchData();
            data.setType("txt");
            data.setBillNo(billNo);
            data.setTxtPath(txtPath.replace('\\', '/'));
            data.setTxtFile(file.getName());
            data.setMessage("No printer found. TXT saved to: " + data.getTxtPath());
            return data;
        } catch (Exception ex) {
            throw new RuntimeException("Could not save receipt: " + ex.getMessage());
        }
    }

    private int receiptWidth(String printerName) {
        return printerName != null && printerName.contains("58") ? WIDTH_58 : WIDTH_80;
    }

    /**
     * Send ESC/POS bytes as RAW — not a Windows page job.
     * GDI/XPS printing is what feeds a blank extra page and skips the cutter.
     */
    private boolean sendRaw(String printerName, byte[] data) {
        String[] paths = {
                "\\\\localhost\\" + printerName,
                "\\\\.\\" + printerName
        };
        for (String path : paths) {
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(path)) {
                fos.write(data);
                fos.flush();
                return true;
            } catch (Exception ignored) {
                // try next path
            }
        }
        try {
            Doc doc = new SimpleDoc(data, DocFlavor.BYTE_ARRAY.AUTOSENSE, null);
            PrintService service = findPrintService(printerName);
            if (service == null) {
                return false;
            }
            service.createPrintJob().print(doc, null);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private PrintService findPrintService(String printerName) {
        if (printerName == null || printerName.isBlank()) {
            return null;
        }
        PrintService[] services = PrintServiceLookup.lookupPrintServices(null, null);
        for (PrintService service : services) {
            if (service.getName().toLowerCase().contains(printerName.toLowerCase())) {
                return service;
            }
        }
        return null;
    }

    private String writeTxt(PrintBillData bill, int width) throws Exception {
        File dir = new File(System.getProperty("user.dir"), "bills");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        String safe = bill.getBillDisplay().replace("/", "-").replace("\\", "-").replace(" ", "_");
        File file = new File(dir, "Bill_" + safe + ".txt");
        try (FileWriter writer = new FileWriter(file, StandardCharsets.UTF_8)) {
            writer.write(buildPlainText(bill, width));
        }
        return file.getAbsolutePath();
    }

    private byte[] buildReceipt(PrintBillData bill, int width) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, INIT);
        write(out, FONT_NORMAL);
        write(out, FONT_A);
        write(out, ALIGN_CENTER);
        write(out, BOLD_ON);
        write(out, nz(bill.getCompanyName()) + "\n");
        write(out, BOLD_OFF);
        writeAddress(out, bill.getCompanyAddress());
        if (!blank(bill.getCompanyGstin())) {
            write(out, "GSTIN: " + bill.getCompanyGstin() + "\n");
        }
        write(out, divider(width));
        write(out, ALIGN_LEFT);
        String date = nz(bill.getDate());
        write(out, padRight("Bill: " + nz(bill.getBillDisplay()), width - date.length()) + date + "\n");
        write(out, "Cust: " + nz(bill.getCustomerName()) + "\n");
        if (hasValue(bill.getCustomerPhone())) {
            write(out, "Ph: " + bill.getCustomerPhone() + "\n");
        }
        if (hasValue(bill.getCustomerGstin())) {
            write(out, "GSTIN: " + bill.getCustomerGstin() + "\n");
        }
        write(out, divider(width));
        write(out, BOLD_ON);
        write(out, itemHeader(width));
        write(out, BOLD_OFF);
        write(out, divider(width));
        Totals totals = writeItems(out, bill, width);
        write(out, divider(width));
        write(out, formatTotal("Items:", String.valueOf((int) totals.qty), width));
        if (totals.discount > 0) {
            write(out, formatTotal("Item Disc:", "-Rs " + DF.format(totals.discount), width));
        }
        if (totals.extra > 0) {
            write(out, formatTotal("Extra Disc:", "-Rs " + DF.format(totals.extra), width));
        }
        write(out, divider(width));
        write(out, BOLD_ON);
        write(out, formatTotal("TOTAL:", "Rs " + DF.format(totals.finalPaid), width));
        write(out, BOLD_OFF);
        write(out, divider(width));
        write(out, formatTotal("Paid:", "Rs " + DF.format(n(bill.getPaid())), width));
        if (n(bill.getBalance()) != 0) {
            write(out, BOLD_ON);
            String label = bill.getBalance() > 0 ? "Balance:" : "Change:";
            write(out, formatTotal(label, "Rs " + DF.format(Math.abs(bill.getBalance())), width));
            write(out, BOLD_OFF);
        }
        if (totals.gst > 0) {
            write(out, divider(width));
            write(out, BOLD_ON);
            write(out, "GST Summary:\n");
            write(out, BOLD_OFF);
            writeGst(out, totals, width);
        }
        write(out, divider(width));
        write(out, ALIGN_CENTER);
        write(out, nz(bill.getAmountInWords()).toUpperCase() + "\n");
        write(out, "Thank You! Visit Again\n");
        write(out, FEED_4_LINES);
        write(out, CUT_FEED);
        write(out, CUT_PARTIAL);
        return out.toByteArray();
    }

    private String buildPlainText(PrintBillData bill, int width) {
        StringBuilder sb = new StringBuilder();
        sb.append(center(nz(bill.getCompanyName()), width)).append('\n');
        if (!blank(bill.getCompanyAddress())) {
            for (String line : bill.getCompanyAddress().split("\\r?\\n")) {
                if (!blank(line)) {
                    sb.append(center(line.trim(), width)).append('\n');
                }
            }
        }
        if (!blank(bill.getCompanyGstin())) {
            sb.append(center("GSTIN: " + bill.getCompanyGstin(), width)).append('\n');
        }
        sb.append(divider(width));
        String date = nz(bill.getDate());
        sb.append(padRight("Bill: " + nz(bill.getBillDisplay()), width - date.length())).append(date).append('\n');
        sb.append("Cust: ").append(nz(bill.getCustomerName())).append('\n');
        if (hasValue(bill.getCustomerPhone())) {
            sb.append("Ph: ").append(bill.getCustomerPhone()).append('\n');
        }
        if (hasValue(bill.getCustomerGstin())) {
            sb.append("GSTIN: ").append(bill.getCustomerGstin()).append('\n');
        }
        sb.append(divider(width)).append(itemHeader(width)).append(divider(width));
        Totals totals = appendItems(sb, bill, width);
        sb.append(divider(width));
        sb.append(formatTotal("Items:", String.valueOf((int) totals.qty), width));
        if (totals.discount > 0) {
            sb.append(formatTotal("Item Disc:", "-Rs " + DF.format(totals.discount), width));
        }
        if (totals.extra > 0) {
            sb.append(formatTotal("Extra Disc:", "-Rs " + DF.format(totals.extra), width));
        }
        sb.append(divider(width));
        sb.append(formatTotal("TOTAL:", "Rs " + DF.format(totals.finalPaid), width));
        sb.append(divider(width));
        sb.append(formatTotal("Paid:", "Rs " + DF.format(n(bill.getPaid())), width));
        if (n(bill.getBalance()) != 0) {
            String label = bill.getBalance() > 0 ? "Balance:" : "Change:";
            sb.append(formatTotal(label, "Rs " + DF.format(Math.abs(bill.getBalance())), width));
        }
        if (totals.gst > 0) {
            sb.append(divider(width)).append("GST Summary:\n");
            List<Integer> rates = new ArrayList<>(totals.taxable.keySet());
            Collections.sort(rates);
            for (Integer rate : rates) {
                if (rate > 0) {
                    sb.append("GST").append(rate).append("% Txbl:Rs").append(DF.format(totals.taxable.get(rate))).append('\n');
                    sb.append("CGST:Rs").append(DF.format(totals.cgst.get(rate)))
                            .append(" SGST:Rs").append(DF.format(totals.sgst.get(rate))).append('\n');
                }
            }
            sb.append(formatTotal("Total GST:", "Rs " + DF.format(totals.gst), width));
        }
        sb.append(divider(width));
        sb.append(center(nz(bill.getAmountInWords()).toUpperCase(), width)).append('\n');
        sb.append(center("Thank You! Visit Again", width)).append("\n\n");
        return sb.toString();
    }

    private Totals writeItems(ByteArrayOutputStream out, PrintBillData bill, int width) {
        Totals totals = new Totals();
        totals.extra = n(bill.getExtraDiscount());
        if (bill.getItems() == null) {
            return totals;
        }
        for (PrintBillData.PrintLineData item : bill.getItems()) {
            addItemTotals(totals, item);
            String display = itemDisplayName(item);
            if (needsRaster(display)) {
                if (!writeRasterText(out, display, width)) {
                    String english = nz(item.getName());
                    int gstPer = item.getGst() == null ? 0 : item.getGst();
                    if (gstPer > 0) {
                        english = english + " (" + gstPer + "%)";
                    }
                    write(out, wrapName(english, width));
                }
            } else {
                write(out, wrapName(display, width));
            }
            write(out, itemNumbers(item, width));
            if (n(item.getDiscount()) > 0) {
                write(out, padLeft("Disc: -" + DF.format(n(item.getDiscount())), width) + "\n");
            }
        }
        totals.finalPaid = totals.amount - totals.extra;
        return totals;
    }

    private Totals appendItems(StringBuilder sb, PrintBillData bill, int width) {
        Totals totals = new Totals();
        totals.extra = n(bill.getExtraDiscount());
        if (bill.getItems() == null) {
            return totals;
        }
        for (PrintBillData.PrintLineData item : bill.getItems()) {
            addItemTotals(totals, item);
            sb.append(itemRow(
                    itemDisplayName(item),
                    qtyStr(item.getQty()),
                    DF.format(n(item.getMrp()) > 0 ? n(item.getMrp()) : n(item.getPrice())),
                    DF.format(n(item.getPrice())),
                    DF.format(n(item.getTotal())),
                    item.getGst() == null ? 0 : item.getGst(),
                    width
            ));
            if (n(item.getDiscount()) > 0) {
                sb.append(padLeft("Disc: -" + DF.format(n(item.getDiscount())), width)).append('\n');
            }
        }
        totals.finalPaid = totals.amount - totals.extra;
        return totals;
    }

    private void writeGst(ByteArrayOutputStream out, Totals totals, int width) {
        List<Integer> rates = new ArrayList<>(totals.taxable.keySet());
        Collections.sort(rates);
        for (Integer rate : rates) {
            if (rate > 0) {
                write(out, "GST" + rate + "% Txbl:Rs" + DF.format(totals.taxable.get(rate)) + "\n");
                write(out, "CGST:Rs" + DF.format(totals.cgst.get(rate)) + " SGST:Rs" + DF.format(totals.sgst.get(rate)) + "\n");
            }
        }
        write(out, BOLD_ON);
        write(out, formatTotal("Total GST:", "Rs " + DF.format(totals.gst), width));
        write(out, BOLD_OFF);
    }

    private void writeAddress(ByteArrayOutputStream out, String address) {
        if (blank(address)) {
            return;
        }
        for (String line : address.split("\\r?\\n")) {
            if (!blank(line)) {
                write(out, line.trim() + "\n");
            }
        }
    }

    private String itemHeader(int width) {
        int[] cols = numberCols(width);
        return "ITEM\n"
                + padLeft("QTY", cols[0])
                + padLeft("MRP", cols[1])
                + padLeft("RATE", cols[2])
                + padLeft("AMT", cols[3])
                + "\n";
    }

    private void addItemTotals(Totals totals, PrintBillData.PrintLineData item) {
        double qty = n(item.getQty());
        double disc = n(item.getDiscount());
        double total = n(item.getTotal());
        int gstPer = item.getGst() == null ? 0 : item.getGst();
        double taxable = total / (1 + (gstPer / 100.0));
        double gstAmt = total - taxable;
        totals.qty += qty;
        totals.amount += total;
        totals.discount += disc;
        totals.gst += gstAmt;
        totals.taxable.merge(gstPer, taxable, Double::sum);
        totals.cgst.merge(gstPer, gstAmt / 2, Double::sum);
        totals.sgst.merge(gstPer, gstAmt / 2, Double::sum);
    }

    private String itemDisplayName(PrintBillData.PrintLineData item) {
        String display = printName(item);
        int gstPer = item.getGst() == null ? 0 : item.getGst();
        if (gstPer > 0) {
            display = display + " (" + gstPer + "%)";
        }
        return display;
    }

    private String printName(PrintBillData.PrintLineData item) {
        String tamil = nz(item.getTamilName()).trim();
        if (!tamil.isEmpty()) {
            return tamil;
        }
        return nz(item.getName());
    }

    private String itemNumbers(PrintBillData.PrintLineData item, int width) {
        int[] cols = numberCols(width);
        return padLeft(qtyStr(item.getQty()), cols[0])
                + padLeft(DF.format(n(item.getMrp()) > 0 ? n(item.getMrp()) : n(item.getPrice())), cols[1])
                + padLeft(DF.format(n(item.getPrice())), cols[2])
                + padLeft(DF.format(n(item.getTotal())), cols[3])
                + "\n";
    }

    private boolean needsRaster(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 127) {
                return true;
            }
        }
        return false;
    }

    /**
     * Cheap ESC/POS printers have no Tamil glyphs. Draw the name with a Windows
     * Tamil font and send it as a 1-bit raster (GS v 0).
     */
    private boolean writeRasterText(ByteArrayOutputStream out, String text, int width) {
        try {
            int maxDots = width == WIDTH_58 ? 384 : 576;
            int fontSize = width == WIDTH_58 ? 18 : 22;
            Font font = tamilFont(fontSize);
            if (font.canDisplayUpTo(text) != -1) {
                return false;
            }
            BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
            Graphics2D g0 = probe.createGraphics();
            g0.setFont(font);
            FontMetrics fm = g0.getFontMetrics();
            List<String> lines = wrapByPixels(text, fm, maxDots - 8);
            int lineH = Math.max(fm.getHeight(), fontSize + 4);
            int imgH = Math.max(lineH * lines.size() + 2, lineH);
            g0.dispose();

            BufferedImage img = new BufferedImage(maxDots, imgH, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, maxDots, imgH);
            g.setColor(Color.BLACK);
            g.setFont(font);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            int y = fm.getAscent() + 1;
            for (String line : lines) {
                g.drawString(line, 0, y);
                y += lineH;
            }
            g.dispose();
            write(out, ALIGN_LEFT);
            writeRaster(out, img);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private Font tamilFont(int size) {
        String[] names = {"Nirmala UI", "Latha", "Vijaya", "Noto Sans Tamil", "Tamil Sangam MN"};
        String[] available = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
        for (String want : names) {
            for (String have : available) {
                if (have.equalsIgnoreCase(want)) {
                    return new Font(have, Font.PLAIN, size);
                }
            }
        }
        return new Font("SansSerif", Font.PLAIN, size);
    }

    private List<String> wrapByPixels(String text, FontMetrics fm, int maxPx) {
        List<String> lines = new ArrayList<>();
        String[] words = text.split(" ");
        StringBuilder cur = new StringBuilder();
        for (String word : words) {
            String trial = cur.length() == 0 ? word : cur + " " + word;
            if (fm.stringWidth(trial) <= maxPx) {
                cur.setLength(0);
                cur.append(trial);
                continue;
            }
            if (cur.length() > 0) {
                lines.add(cur.toString());
                cur.setLength(0);
            }
            if (fm.stringWidth(word) <= maxPx) {
                cur.append(word);
                continue;
            }
            StringBuilder chunk = new StringBuilder();
            for (int i = 0; i < word.length(); ) {
                int cp = word.codePointAt(i);
                String next = chunk.toString() + Character.toString(cp);
                if (chunk.length() > 0 && fm.stringWidth(next) > maxPx) {
                    lines.add(chunk.toString());
                    chunk.setLength(0);
                }
                chunk.appendCodePoint(cp);
                i += Character.charCount(cp);
            }
            cur.append(chunk);
        }
        if (cur.length() > 0) {
            lines.add(cur.toString());
        }
        if (lines.isEmpty()) {
            lines.add("");
        }
        return lines;
    }

    private void writeRaster(ByteArrayOutputStream out, BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int widthBytes = (w + 7) / 8;
        byte[] payload = new byte[widthBytes * h];
        int i = 0;
        for (int y = 0; y < h; y++) {
            for (int xb = 0; xb < widthBytes; xb++) {
                int b = 0;
                for (int bit = 0; bit < 8; bit++) {
                    int x = xb * 8 + bit;
                    if (x >= w) {
                        continue;
                    }
                    int rgb = img.getRGB(x, y);
                    int lum = ((rgb >> 16) & 255) + ((rgb >> 8) & 255) + (rgb & 255);
                    if (lum < 420) {
                        b |= 0x80 >> bit;
                    }
                }
                payload[i++] = (byte) b;
            }
        }
        write(out, new byte[]{
                0x1D, 0x76, 0x30, 0x00,
                (byte) (widthBytes & 0xFF), (byte) ((widthBytes >> 8) & 0xFF),
                (byte) (h & 0xFF), (byte) ((h >> 8) & 0xFF)
        });
        write(out, payload);
    }

    private String itemRow(String name, String qty, String mrp, String rate, String amt, int gstPer, int width) {
        String display = name == null ? "" : name;
        if (gstPer > 0 && !display.contains("(" + gstPer + "%)")) {
            display = display + " (" + gstPer + "%)";
        }
        int[] cols = numberCols(width);
        return wrapName(display, width)
                + padLeft(qty, cols[0])
                + padLeft(mrp, cols[1])
                + padLeft(rate, cols[2])
                + padLeft(amt, cols[3])
                + "\n";
    }

    /** QTY / MRP / RATE / AMT — wide enough for 5+ digit amounts. */
    private int[] numberCols(int width) {
        if (width == WIDTH_58) {
            return new int[]{4, 9, 9, 10};
        }
        return new int[]{6, 13, 14, 15};
    }

    private String wrapName(String name, int width) {
        if (name == null || name.isBlank()) {
            return "\n";
        }
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < name.length()) {
            int end = Math.min(i + width, name.length());
            sb.append(name, i, end).append('\n');
            i = end;
        }
        return sb.toString();
    }

    private String formatTotal(String label, String value, int width) {
        int padding = Math.max(1, width - label.length() - value.length());
        return label + " ".repeat(padding) + value + "\n";
    }

    private String divider(int width) {
        return "-".repeat(width) + "\n";
    }

    private String padRight(String s, int width) {
        if (s == null) s = "";
        if (s.length() >= width) return s.substring(0, width);
        return s + " ".repeat(width - s.length());
    }

    private String padLeft(String s, int width) {
        if (s == null) s = "";
        if (s.length() >= width) return s;
        return " ".repeat(width - s.length()) + s;
    }

    private String center(String text, int width) {
        if (text == null) text = "";
        if (text.length() >= width) return text.substring(0, width);
        int left = (width - text.length()) / 2;
        return " ".repeat(left) + text + " ".repeat(width - text.length() - left);
    }

    private void write(ByteArrayOutputStream out, byte[] data) {
        out.writeBytes(data);
    }

    private void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private boolean hasValue(String value) {
        return !blank(value) && !"-".equals(value);
    }

    private String nz(String value) {
        return value == null ? "" : value;
    }

    private double n(Double value) {
        return value == null ? 0 : value;
    }

    private String qtyStr(Double qty) {
        if (qty == null) return "0";
        if (qty == Math.rint(qty)) return String.valueOf(qty.intValue());
        return String.valueOf(qty);
    }

    private static class Totals {
        double qty;
        double amount;
        double discount;
        double extra;
        double gst;
        double finalPaid;
        Map<Integer, Double> taxable = new HashMap<>();
        Map<Integer, Double> cgst = new HashMap<>();
        Map<Integer, Double> sgst = new HashMap<>();
    }
}
