package com.geeke.toll.service;



import com.geeke.common.data.Page;
import com.geeke.common.service.ServiceException;
import com.geeke.outpatient.entity.Patient;
import com.geeke.toll.dao.OutpatientLogDao;
import com.geeke.toll.entity.*;
import com.geeke.utils.StringUtils;
import com.geeke.utils.excel.ExcelExportBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.servlet.http.HttpServletResponse;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.format.SignStyle;
import java.time.temporal.ChronoField;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Nhật ký khám ngoại trúService
 * @author lc
 * @version 2022-06-15
 */
 
@Service("outpatientLogService")
@Transactional(readOnly = true)
public class OutpatientLogService {
    @Autowired
    private OutpatientLogDao outpatientLogDao;

    public OutpatientLog getLogs(String id) {
        return outpatientLogDao.getLogs(id);
    }

    /** X1: company của lượt khám / bệnh nhân, phục vụ kiểm tra sở hữu ở controller. */
    public String getRegistrationCompanyId(String id) {
        return outpatientLogDao.getRegistrationCompanyId(id);
    }

    public String getPatientCompanyId(String patientId) {
        return outpatientLogDao.getPatientCompanyId(patientId);
    }

    // DS802 C1 (mau DS630 o SupplierStorageService): chi chap nhan cac
    // dinh dang ngay ma MySQL chap nhan (yyyy-MM-dd (+ HH:mm[:ss]),
    // yyyy/MM/dd, yyyy.MM.dd, ISO 'T', yyyyMMdd, thang/ngay 1-2 chu so).
    // commons-lang3 DateUtils.parseDate khong dung duoc — no rollover
    // lenient ("2026-13-40" van parse thanh 2027-02-09) nen gia tri hong
    // van lot xuong MySQL 1525; java.time STRICT moi chan dung.
    private static DateTimeFormatter dateFmt(String sep) {
        return new DateTimeFormatterBuilder()
                .appendValue(ChronoField.YEAR, 4)
                .appendLiteral(sep)
                .appendValue(ChronoField.MONTH_OF_YEAR, 1, 2, SignStyle.NOT_NEGATIVE)
                .appendLiteral(sep)
                .appendValue(ChronoField.DAY_OF_MONTH, 1, 2, SignStyle.NOT_NEGATIVE)
                .toFormatter().withResolverStyle(ResolverStyle.STRICT);
    }

    private static DateTimeFormatter dateTimeFmt(String sep) {
        return new DateTimeFormatterBuilder()
                .appendValue(ChronoField.YEAR, 4)
                .appendLiteral(sep)
                .appendValue(ChronoField.MONTH_OF_YEAR, 1, 2, SignStyle.NOT_NEGATIVE)
                .appendLiteral(sep)
                .appendValue(ChronoField.DAY_OF_MONTH, 1, 2, SignStyle.NOT_NEGATIVE)
                .appendLiteral(' ')
                .appendValue(ChronoField.HOUR_OF_DAY, 1, 2, SignStyle.NOT_NEGATIVE)
                .appendLiteral(':')
                .appendValue(ChronoField.MINUTE_OF_HOUR, 1, 2, SignStyle.NOT_NEGATIVE)
                .optionalStart().appendLiteral(':')
                .appendValue(ChronoField.SECOND_OF_MINUTE, 1, 2, SignStyle.NOT_NEGATIVE)
                .optionalEnd()
                .parseDefaulting(ChronoField.SECOND_OF_MINUTE, 0)
                .toFormatter().withResolverStyle(ResolverStyle.STRICT);
    }

    private static final DateTimeFormatter[] DATE_FORMATTERS = {
            dateTimeFmt("-"), dateTimeFmt("/"), dateTimeFmt("."),
            dateFmt("-"), dateFmt("/"), dateFmt("."),
            DateTimeFormatter.ISO_LOCAL_DATE_TIME.withResolverStyle(ResolverStyle.STRICT),
            DateTimeFormatter.BASIC_ISO_DATE.withResolverStyle(ResolverStyle.STRICT)
    };

    private static void checkDateParam(String value, String label) {
        if (StringUtils.isBlank(value)) {
            return;
        }
        String v = value.trim();
        for (DateTimeFormatter f : DATE_FORMATTERS) {
            try {
                LocalDateTime.parse(v, f);
                return;
            } catch (DateTimeParseException ignored) {
            }
            try {
                LocalDate.parse(v, f);
                return;
            } catch (DateTimeParseException ignored) {
            }
        }
        throw new ServiceException("Ngày " + label + " không hợp lệ: " + value);
    }

    public Page<OutpatientLog> listLog(OutpatientLogRc outpatientLogRc){
        // DS802 C1: kssj/jssj la String tho tu body, mapper so sanh thang
        // voi DATETIME (reception_end_date BETWEEN #{kssj} AND #{jssj}).
        // Chuoi khong phai ngay lam MySQL nem 1525 -> UncategorizedSQLException;
        // duong list (khong boc) ve 400 qua handler, nhung duong exportExcel
        // boc moi exception thanh RuntimeException nen ve 500 (probe P2/P3).
        // Fail-closed 400 truoc moi goi DAO, mau DS630 (STRICT, chi nhan
        // cac dinh dang MySQL chap nhan). Trong/null giu nguyen.
        checkDateParam(outpatientLogRc.getKssj(), "bắt đầu");
        checkDateParam(outpatientLogRc.getJssj(), "kết thúc");
        // DS204: chan limit vuot tran 10000 / limit am / offset am
        // (PageRequest.MAX_PAGE_SIZE) — truoc day limit client di thang
        // vao LIMIT #{limit} o getOutpatientLog/getOutpatientlist khong
        // co guard nao.
        if (!outpatientLogRc.isValidLimit()) {
            throw new IllegalArgumentException("Invalid limit: " + outpatientLogRc.getLimit());
        }
        if (!outpatientLogRc.isValidOffset()) {
            throw new IllegalArgumentException("Invalid offset: " + outpatientLogRc.getOffset());
        }
        // DS804: total la tong so dong THAT (count khong phan trang),
        // khong phai list.size() (= page size, probe P5: limit=2 tra
        // total 2/2/0 trong khi that co 4 dong). getOutpatientLog truoc
        // day la ban sao y het getOutpatientlist va chi dung de dem —
        // bo luon 1 truy van thua, chi goi count + getOutpatientlist.
        int total = outpatientLogDao.countOutpatientLog(outpatientLogRc);
        List<OutpatientLog> list2=null;
        if(total>0){
            List<OutpatientLog> outpatientlist = outpatientLogDao.getOutpatientlist(outpatientLogRc);
            Patient patient = new Patient();
            List<Patient> povert = outpatientLogDao.getPovert(patient);
            for (OutpatientLog student : outpatientlist) {
                for (Patient po : povert) {
                    if (student.getCertificate().equals(po.getCard())) {
                        student.setPoverty(po.getPoverty());
                    }
                }
            }
            list2=outpatientlist;

            // list2=outpatientLogDao.getOutpatientlist(outpatientLogRc);
        }
        return new Page<>((long) total,list2);
    }

    @Transactional(readOnly = false)
    public int updateLog(OutpatientLog outpatientLogRc) {
        // DS117: null body — framework chan JSON-null o tang controller
        // nhung service tu ve (truoc day controller NPE o getId() truoc
        // ca khi vao service). Id la thi WHERE khong khop; id khong ton
        // tai thi UPDATE join khop 0 dong — ca hai 400 thay vi 200 rows
        // 0 silent. Chi kiem tra registration TON TAI (qua
        // getRegistrationCompanyId), khong dung rows==0: UPDATE join
        // registration+patient+medical_record+sys_user nen dong dang ky
        // that nhung thieu patient/doctor van tra 0 rows hop le (vd.
        // registration seed chi co 1 dong, patient/doctor NULL).
        // DS805: getRegistrationCompanyId nay chi tra company khi
        // a.del_flag='0' nen dang ky da xoa mem cung 400 "khong ton tai"
        // nhu id la (probe C3f); UPDATE cung loc a/m.del_flag='0' de
        // khong ghi de dong da xoa neu goi DAO truc tiep (probe C3d).
        if (outpatientLogRc == null) {
            throw new ServiceException("Nhật ký khám ngoại trú không được để trống");
        }
        if (StringUtils.isBlank(outpatientLogRc.getId())) {
            throw new ServiceException("Đăng ký khám không được để trống");
        }
        if (outpatientLogDao.getRegistrationCompanyId(outpatientLogRc.getId()) == null) {
            throw new ServiceException("Đăng ký khám không tồn tại");
        }
        // DS806: guard benh nhan — PUT len luot live nhung benh nhan da
        // xoa mem truoc day ghi de hang patient da xoa (probe C1f);
        // getLivePatientIdByRegistrationId chi tra id khi p.del_flag='0'
        // nen benh nhan da xoa cung 400 nhu khong ton tai; UPDATE cung
        // loc p.del_flag='0' (phong thu sau).
        if (outpatientLogDao.getLivePatientIdByRegistrationId(outpatientLogRc.getId()) == null) {
            throw new ServiceException("Bệnh nhân không tồn tại");
        }
        // DS807: guard bác sĩ — PUT lên lượt live nhưng bác sĩ đã
        // xóa mềm trước đây ghi đè hàng sys_user đã xóa (probe C1g);
        // getLiveDoctorIdByRegistrationId chỉ trả id khi s.del_flag='0'
        // nên bác sĩ đã xóa cũng 400 như không tồn tại; UPDATE cũng
        // lọc s.del_flag='0' (phòng thủ sau).
        if (outpatientLogDao.getLiveDoctorIdByRegistrationId(outpatientLogRc.getId()) == null) {
            throw new ServiceException("Bác sĩ không tồn tại");
        }
        // DS485: chan sex gia mao ngoai mien truoc khi ghi —
        // mapper updateLog ghi thang p.gender = #{sex} len patient,
        // bypass hoan toan guard DS403 cua
        // PatientService.save/wxSave/bulkInsert/bulkUpdate.
        // Mien = 2 gia tri dict gender live (gender_0 'Nam',
        // gender_1 'Nu'); gender_2 'ceshi' la du lieu test rac
        // (del_flag='1', 0 tham chieu live). Null/blank -> 400 vi
        // cot patient.gender varchar(64) NOT NULL (tien le DS403).
        checkOutpatientLogSexValues(outpatientLogRc);
        // DS465: chan initialVisit gia mao ngoai mien truoc khi ghi —
        // mapper updateLog ghi thang a.source = #{initialVisit} len
        // registration, bypass hoan toan guard DS422 cua
        // RegistrationService.save/bulkInsert/bulkUpdate/wxSave.
        // Mien = 4 gia tri dict registrationSource live (DS422:
        // registrationSource_0/_2/_3 + 'registrationSourc_1' loi chinh
        // ta thieu 'e') + 'registrationSource_1' (gia tri cung 'Tai
        // kham' cua chinh UI so kham o endpoint nay — chan no se vo
        // luong sua so that; mien RegistrationService giu nguyen 4
        // gia tri). Null/blank giu hop le (cot varchar(64) NULL-able).
        checkOutpatientLogInitialVisitValues(outpatientLogRc);
        // DS286: chan 2 ngay tuong lai truoc khi ghi — mapper updateLog
        // ghi thang a.reception_end_date = visitDate va
        // a.morbidity_time = morbidityDate len registration, bypass
        // hoan toan guard DS282 (receptionEndDate) / DS271 (morbidityTime)
        // cua RegistrationService.save/bulkInsert/bulkUpdate/wxSave.
        checkOutpatientLogDatesNotFuture(outpatientLogRc);
        // DS288: chan cap ngay dao nguoc — ngay phat benh sau ngay kham
        // (cung luot kham) la khong the: benh nhan khong the duoc tiep
        // nhan vi mot benh chua phat. So sanh theo ngay lich GMT+7 nhu
        // DS286; bang nhau giu hop le (phat benh dung ngay kham la
        // binh thuong), mot trong hai null giu hop le (cot nullable).
        // Chi so cap trong payload la du: mapper ghi de CA HAI cot tu
        // payload nen payload thieu mot ngay khong bao gio de lai cap
        // dao nguoc da luu (khac DS283 phai gop voi stored).
        checkOutpatientLogDateOrder(outpatientLogRc);
        return outpatientLogDao.updateLog(outpatientLogRc);
    }

    // DS465: initialVisit ngoai mien -> 400 (xem ghi chu o updateLog).
    private static void checkOutpatientLogInitialVisitValues(OutpatientLog outpatientLogRc) {
        if (outpatientLogRc == null) {
            return;
        }
        String initialVisit = outpatientLogRc.getInitialVisit();
        if (StringUtils.isBlank(initialVisit)) {
            return;
        }
        if (!"registrationSource_0".equals(initialVisit)
                && !"registrationSource_2".equals(initialVisit)
                && !"registrationSource_3".equals(initialVisit)
                && !"registrationSourc_1".equals(initialVisit)
                && !"registrationSource_1".equals(initialVisit)) {
            throw new ServiceException("Nguồn đăng ký khám không hợp lệ.");
        }
    }

    // DS485: sex ngoai mien -> 400 (xem ghi chu o updateLog).
    // Null/blank cung 400 vi cot patient.gender NOT NULL
    // (tien le DS403 checkPatientGenderValues).
    private static void checkOutpatientLogSexValues(OutpatientLog outpatientLogRc) {
        if (outpatientLogRc == null) {
            return;
        }
        String sex = outpatientLogRc.getSex();
        if (StringUtils.isBlank(sex)) {
            throw new ServiceException("Giới tính không được để trống");
        }
        if (!"gender_0".equals(sex) && !"gender_1".equals(sex)) {
            throw new ServiceException("Giới tính không hợp lệ: " + sex);
        }
    }

    // DS286: ngay kham benh / ngay phat benh khong duoc la ngay tuong lai
    // — benh nhan khong the duoc tiep nhan vao ngay mai, benh chua phat
    // khong the co thoi gian phat benh sau hom nay. So sanh theo ngay
    // trong vung gio phong kham GMT+7 (DB_ZONE, nhu DS271/DS282): hom
    // nay va qua khu giu nguyen (ghi bu, ghi tre hop le), null giu
    // nguyen (cot nullable). Chi duong ghi duy nhat cua OutpatientLog
    // la updateLog; getLogs/list/export khong ghi ngay nao.
    private static final ZoneId DB_ZONE = ZoneId.of("GMT+7");

    private static void checkOutpatientLogDatesNotFuture(OutpatientLog outpatientLogRc) {
        if (outpatientLogRc == null) {
            return;
        }
        LocalDate today = LocalDate.now(DB_ZONE);
        if (outpatientLogRc.getVisitDate() != null
                && outpatientLogRc.getVisitDate().toInstant().atZone(DB_ZONE).toLocalDate().isAfter(today)) {
            throw new ServiceException("Ngày khám bệnh không được là ngày tương lai.");
        }
        if (outpatientLogRc.getMorbidityDate() != null
                && outpatientLogRc.getMorbidityDate().toInstant().atZone(DB_ZONE).toLocalDate().isAfter(today)) {
            throw new ServiceException("Ngày phát bệnh không được là ngày tương lai.");
        }
    }

    // DS288: ngay phat benh khong duoc sau ngay kham benh (xem ghi chu
    // o updateLog).
    private static void checkOutpatientLogDateOrder(OutpatientLog outpatientLogRc) {
        if (outpatientLogRc == null
                || outpatientLogRc.getVisitDate() == null
                || outpatientLogRc.getMorbidityDate() == null) {
            return;
        }
        if (outpatientLogRc.getMorbidityDate().toInstant().atZone(DB_ZONE).toLocalDate()
                .isAfter(outpatientLogRc.getVisitDate().toInstant().atZone(DB_ZONE).toLocalDate())) {
            throw new ServiceException("Ngày phát bệnh không được sau ngày khám bệnh.");
        }
    }

    public List<Patient> getPoverty(String patientId) {
        List<Patient> poverty = outpatientLogDao.getPoverty(patientId);
        return poverty;
    }

    public void exportExcel(OutpatientLogRc outpatientLogRc, HttpServletResponse response) throws Exception {
        // DS802 C1: xem checkDateParam o listLog — ngay sai ve 400 truoc
        // khi xuong DAO, thay vi 500 qua lop boc RuntimeException o controller.
        checkDateParam(outpatientLogRc.getKssj(), "bắt đầu");
        checkDateParam(outpatientLogRc.getJssj(), "kết thúc");
        // DS204: export lay theo trang 10000 dong roi gop (DS203 pattern)
        // thay cho limit cua client — truoc day exportExcel dung
        // getOutpatientLog voi limit client nen limit=1000000 lay het bang
        // mot lan. Ghi de limit/offset cua body o day; listLog van giu
        // guard rieng o tren.
        List<OutpatientLog> list = new ArrayList<>();
        int exportOffset = 0;
        while (true) {
            outpatientLogRc.setOffset(exportOffset);
            outpatientLogRc.setLimit(com.geeke.common.data.PageRequest.MAX_PAGE_SIZE);
            List<OutpatientLog> page = outpatientLogDao.getOutpatientLog(outpatientLogRc);
            list.addAll(page);
            if (page.size() < com.geeke.common.data.PageRequest.MAX_PAGE_SIZE) {
                break;
            }
            exportOffset += com.geeke.common.data.PageRequest.MAX_PAGE_SIZE;
        }
        // ITER66 item 2: EasyExcel kèm POI cũ không có
        // Cell.setCellValue(LocalDateTime); EasyExcel tự đổi ô java.util.Date
        // sang LocalDateTime rồi ném NoSuchMethodError giữa chừng khi ghi
        // (response đã commit nên client chỉ thấy 200 + body rỗng — đã probe
        // pre-fix). Vì vậy chuyển 2 cột ngày sang chuỗi định dạng trước khi
        // ghi, để EasyExcel chỉ ghi ô chuỗi; không đổi phiên bản POI/EasyExcel,
        // không đổi ExcelExportBuilder (ảnh hưởng mọi đường xuất khác).
        SimpleDateFormat dateFmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (OutpatientLog log : list) {
            Map<String, Object> row = new HashMap<>();
            row.put("patientName", log.getPatientName());
            row.put("patriarchName", log.getPatriarchName());
            row.put("sex", log.getSex());
            row.put("age", log.getAge());
            row.put("nation", log.getNation());
            row.put("occupation", log.getOccupation());
            row.put("address", log.getAddress());
            row.put("visitDate", log.getVisitDate() != null ? dateFmt.format(log.getVisitDate()) : "");
            row.put("initialVisit", log.getInitialVisit());
            row.put("bloodPressure", log.getBloodPressure());
            row.put("symptom", log.getSymptom());
            row.put("fever", log.getFever());
            row.put("epidemicDisease", log.getEpidemicDisease());
            row.put("westernDiagnose", log.getWesternDiagnose());
            row.put("chinaDiagnose", log.getChinaDiagnose());
            row.put("infect", log.getInfect());
            row.put("handle", log.getHandle());
            row.put("certificate", log.getCertificate());
            row.put("unit", log.getUnit());
            row.put("signature", log.getSignature());
            row.put("poverty", log.getPoverty());
            row.put("telephone", log.getTelephone());
            row.put("morbidityDate", log.getMorbidityDate() != null ? dateFmt.format(log.getMorbidityDate()) : "");
            row.put("positiveResult", log.getPositiveResult());
            row.put("healthEducation", log.getHealthEducation());
            rows.add(row);
        }
        new ExcelExportBuilder("Nhật ký khám ngoại trú")
            .addColumns(
                new ExcelExportBuilder.Column("Tên bệnh nhân", "patientName"),
                new ExcelExportBuilder.Column("Tên phụ huynh", "patriarchName"),
                new ExcelExportBuilder.Column("Giới tính", "sex"),
                new ExcelExportBuilder.Column("Tuổi bệnh nhân", "age"),
                new ExcelExportBuilder.Column("Dân tộc", "nation"),
                new ExcelExportBuilder.Column("Nghề nghiệp", "occupation"),
                new ExcelExportBuilder.Column("Địa chỉ chi tiết", "address"),
                new ExcelExportBuilder.Column("Ngày khám bệnh", "visitDate"),
                new ExcelExportBuilder.Column("ban đầu/Tái khám", "initialVisit"),
                new ExcelExportBuilder.Column("Huyết áp", "bloodPressure"),
                new ExcelExportBuilder.Column("Triệu chứng lâm sàng", "symptom"),
                new ExcelExportBuilder.Column("Sốt, nhiệt độ cơ thể tăng", "fever"),
                new ExcelExportBuilder.Column("Tiền sử dịch tễ", "epidemicDisease"),
                new ExcelExportBuilder.Column("Chẩn đoán tây y", "westernDiagnose"),
                new ExcelExportBuilder.Column("Chẩn đoán đông y", "chinaDiagnose"),
                new ExcelExportBuilder.Column("Bệnh truyền nhiễm", "infect"),
                new ExcelExportBuilder.Column("Tình hình xử lý", "handle"),
                new ExcelExportBuilder.Column("Số giấy tờ hiệu lực", "certificate"),
                new ExcelExportBuilder.Column("Đơn vị công tác", "unit"),
                new ExcelExportBuilder.Column("Chữ ký bác sĩ", "signature"),
                new ExcelExportBuilder.Column("Cờ hộ nghèo", "poverty"),
                new ExcelExportBuilder.Column("Số điện thoại liên hệ", "telephone"),
                new ExcelExportBuilder.Column("Ngày phát bệnh", "morbidityDate"),
                new ExcelExportBuilder.Column("Kết quả dương tính trong phòng thí nghiệm", "positiveResult"),
                new ExcelExportBuilder.Column("Giáo dục sức khỏe cá thể hóa", "healthEducation")
            )
            .data(rows)
            .write(response, "Nhật ký khám ngoại trú.xlsx");
    }
}