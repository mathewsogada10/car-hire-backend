package ke.carhire.export;

import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class Spreadsheet {
  public static final String MIME =
      "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

  private Spreadsheet() {}

  public static void write(
      OutputStream output, List<String> headers, Iterable<? extends List<?>> rows)
      throws IOException {
    if (headers.isEmpty() || headers.size() > 16384)
      throw new IllegalArgumentException("Excel requires 1 to 16384 columns");
    try (ZipOutputStream zip = new ZipOutputStream(output)) {
      entry(
          zip,
          "[Content_Types].xml",
          """
          <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>
          """);
      entry(
          zip,
          "_rels/.rels",
          """
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>
          """);
      entry(
          zip,
          "xl/workbook.xml",
          """
          <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Records" sheetId="1" r:id="rId1"/></sheets></workbook>
          """);
      entry(
          zip,
          "xl/_rels/workbook.xml.rels",
          """
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>
          """);
      entry(
          zip,
          "xl/styles.xml",
          """
          <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="3"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0"/><xf numFmtId="4" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/></cellXfs><cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>
          """);
      zip.putNextEntry(new ZipEntry("xl/worksheets/sheet1.xml"));
      Writer xml = new BufferedWriter(new OutputStreamWriter(zip, StandardCharsets.UTF_8));
      xml.write(
          "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetViews><sheetView workbookViewId=\"0\"><pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/></sheetView></sheetViews><cols><col min=\"1\" max=\""
              + headers.size()
              + "\" width=\"24\" customWidth=\"1\"/></cols><sheetData>");
      row(xml, 1, headers, true);
      int index = 1;
      for (List<?> values : rows) {
        if (++index > 1048576)
          throw new IllegalArgumentException(
              "Too many rows for one Excel sheet; narrow the search");
        if (values.size() != headers.size())
          throw new IllegalArgumentException("Excel row does not match its columns");
        row(xml, index, values, false);
      }
      xml.write(
          "</sheetData><autoFilter ref=\"A1:"
              + column(headers.size() - 1)
              + index
              + "\"/></worksheet>");
      xml.flush();
      zip.closeEntry();
    }
  }

  private static void row(Writer xml, int index, List<?> values, boolean header)
      throws IOException {
    xml.write("<row r=\"" + index + "\">");
    for (int i = 0; i < values.size(); i++) {
      Object value = values.get(i);
      if (value == null) continue;
      String cell = "<c r=\"" + column(i) + index + "\"";
      if (!header && value instanceof Boolean) {
        xml.write(cell + " t=\"b\"><v>" + ((Boolean) value ? "1" : "0") + "</v></c>");
      } else if (!header
          && value instanceof Number
          && new BigDecimal(value.toString()).precision() <= 15) {
        xml.write(
            cell
                + " s=\""
                + (value instanceof BigDecimal ? "2" : "0")
                + "\"><v>"
                + value
                + "</v></c>");
      } else {
        String text = value.toString();
        if (text.length() > 32767)
          throw new IllegalArgumentException("An Excel cell exceeds 32767 characters");
        xml.write(
            cell
                + " t=\"inlineStr\" s=\""
                + (header ? "1" : "0")
                + "\"><is><t xml:space=\"preserve\">"
                + escape(text)
                + "</t></is></c>");
      }
    }
    xml.write("</row>");
  }

  private static String column(int index) {
    StringBuilder result = new StringBuilder();
    do {
      result.insert(0, (char) ('A' + index % 26));
      index = index / 26 - 1;
    } while (index >= 0);
    return result.toString();
  }

  private static String escape(String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if ((c < 32 && c != 9 && c != 10 && c != 13) || c == 0xfffe || c == 0xffff)
        throw new IllegalArgumentException("Text contains a character Excel cannot represent");
    }
    return text.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;");
  }

  private static void entry(ZipOutputStream zip, String name, String content) throws IOException {
    zip.putNextEntry(new ZipEntry(name));
    zip.write(content.getBytes(StandardCharsets.UTF_8));
    zip.closeEntry();
  }
}
