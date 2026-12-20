package com.hospital.appointments;

import java.io.*;
import java.time.LocalDate;
import java.util.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
class ReportController {
    private final AnalyticsController analytics;
    ReportController(AnalyticsController analytics) { this.analytics = analytics; }

    @GetMapping("/api/analytics/report/{format}")
    @PreAuthorize("hasRole('ADMIN')")
    ResponseEntity<byte[]> download(@PathVariable String format, @RequestParam LocalDate from,
                                    @RequestParam LocalDate to) throws IOException {
        if (!Set.of("xlsx","pdf").contains(format)) throw ApiProblem.bad("Choose PDF or Excel.");
        var data = analytics.dashboard(from,to);
        var rows = new ArrayList<List<Object>>();
        rows.add(List.of("Group","Name","Showed","No-show","Rate %"));
        add(rows,"Doctor",data.byDoctor());
        add(rows,"Department",data.byDepartment());
        add(rows,"Weekday",data.byWeekday());
        boolean pdf = format.equals("pdf");
        String title = "Routine appointments  |  " + from + " to " + to;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .header("Content-Disposition","attachment; filename=attendance-"+from+"-"+to+"."+format)
            .contentType(MediaType.parseMediaType(pdf ? "application/pdf" :
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
            .body(pdf ? pdf(title,rows) : excel(title,rows));
    }

    private static void add(List<List<Object>> rows, String group, List<AnalyticsController.Series> series) {
        for (var s : series) rows.add(List.of(group,s.label(),s.showed(),s.noShows(),
                s.noShowRate()==null ? "-" : s.noShowRate()));
    }

    private static byte[] excel(String title,List<List<Object>> rows) throws IOException {
        try (var book = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            var sheet = book.createSheet("Attendance");
            sheet.createRow(0).createCell(0).setCellValue(title);
            sheet.createFreezePane(0,2);
            for (int i=0;i<5;i++) sheet.setColumnWidth(i,(i==1 ? 44 : 18)*256);
            for (var values : rows) {
                var row = sheet.createRow(sheet.getLastRowNum()+1);
                for(int i=0;i<values.size();i++) {
                    var cell = row.createCell(i);
                    if(values.get(i) instanceof Number n) cell.setCellValue(n.doubleValue());
                    else cell.setCellValue(values.get(i).toString());
                }
            }
            book.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] pdf(String title,List<List<Object>> rows) throws IOException {
        try(var doc = new PDDocument(); var out = new ByteArrayOutputStream()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            var bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
            int[] x = {36,120,380,450,520};
            for(int start=1;start<=Math.max(1,rows.size()-1);start+=36) {
                var page = new PDPage();
                doc.addPage(page);
                try(var pen = new PDPageContentStream(doc,page)) {
                    pen.setNonStrokingColor(0.04f,0.28f,0.26f);
                    line(pen,bold,15,36,740,title);
                    for(int n=0;n<=36 && (n==0 || start+n-1<rows.size());n++) {
                        var row = rows.get(n==0 ? 0 : start+n-1);
                        for(int i=0;i<5;i++) {
                            Object v=row.get(i);
                            String value=v instanceof Double ? String.format(Locale.ROOT,"%.1f",v) : v.toString();
                            value=value.replaceAll("[^ -~]","?");
                            if(i==1 && font.getStringWidth(value)>24500) {
                                while(font.getStringWidth(value)>23000) value=value.substring(0,value.length()-1);
                                value+="...";
                            }
                            line(pen,n==0 ? bold : font,10,x[i],705-18*n,value);
                        }
                    }
                    line(pen,font,9,36,30,"Completed routine visits only     |     Page "+doc.getNumberOfPages());
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }
    private static void line(PDPageContentStream pen,PDFont font,int size,int x,int y,String text) throws IOException {
        pen.beginText();
        pen.setFont(font,size);
        pen.newLineAtOffset(x,y);
        pen.showText(text);
        pen.endText();
    }
}
