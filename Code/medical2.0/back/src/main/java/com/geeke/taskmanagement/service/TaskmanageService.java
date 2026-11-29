package com.geeke.taskmanagement.service;


import com.geeke.common.data.Page;
import com.geeke.outpatient.entity.Blmb;
import com.geeke.sys.entity.SysFile;
import com.geeke.sys.service.SysFileService;
import com.geeke.common.service.ServiceException;
import com.geeke.taskmanagement.dao.TaskmangementDao;
import com.geeke.taskmanagement.dao.taskexecutorDao;
import com.geeke.taskmanagement.entity.*;
import com.geeke.utils.IdGen;
import com.geeke.utils.SessionUtils;
import com.geeke.utils.StringUtils;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Objects;

@Service("taskmanageService")
@Transactional(readOnly = true)
public class TaskmanageService {

    @Autowired
    private TaskmangementDao taskmangementDao;

    @Autowired
    private SysFileService sysFileService;

    @Autowired
    private com.geeke.taskmanagement.dao.taskexecutorDao taskexecutorDao;

    /*
     * Z3f: fail-closed ownership check for writes touching an existing task.
     * release/delete/updateaudit/storage UPDATE by id without checking the
     * old row's company_id, so any permitted token could rewrite another
     * tenant's task. Missing row keeps legacy behaviour (DAO returns 0);
     * empty session keeps legacy behaviour, same pattern as Z3a-Z3e.
     */
    // DS305: han chot nhiem vu (taskdeadline, datetime) da qua khong duoc
    // ghi qua bat ky duong ghi nao -- tao/phat hanh/ban nhap voi han da
    // qua deu vo nghia (tien le DS275/DS276 followUpDate qua khu, DS266
    // wantedDate qua khu). So theo instant (Date.before(now)), khong so
    // theo ngay: deadline co ca gio (form datetime "yyyy-MM-dd HH:mm:ss").
    // null giu hop le (cot nullable). Chi guard khi that su ghi dong:
    // nhanh attach file (countId != "0") o save()/storage() khong ghi
    // dong task nen khong guard; release() chi doi taskstatus nen khong
    // can guard (deadline duoc ghi o storage/update truoc do).
    private static void checkTaskDeadlineNotPast(taskmanagement task) {
        if (task == null || task.getTaskdeadline() == null) {
            return;
        }
        if (task.getTaskdeadline().before(new Date())) {
            throw new ServiceException("Thời hạn nhiệm vụ không được ở trong quá khứ");
        }
    }

    // DS459: trang thai nhiem vu (taskstatus) chi hop le '0' (cho dang)
    // hoac '1' (da dang) -- gia mao qua inserttask() ghi verbatim
    // (Taskmange.xml insertask #{taskstatus}) roi hien sai tren danh
    // sach (releaseatask/index.vue: '0' -> 'Cho dang', con lai ->
    // 'Da dang') va mat het nut thao tac (chi '1' co Xem, chi '0'
    // co Sua/Dang/Xoa). null/blank giu hop le (cot nullable).
    // Chi guard inserttask(): cac duong khac khong ghi taskstatus do
    // nguoi dung dua vao (save() ep '1', storage() ban nhap ep '0',
    // storage() update khong co cot taskstatus, updateaudit() /
    // release() ep '1').
    private static void checkTaskManagementTaskstatusValues(taskmanagement task) {
        if (task == null) {
            return;
        }
        String status = task.getTaskstatus();
        if (StringUtils.isBlank(status)) {
            return;
        }
        if (!"0".equals(status) && !"1".equals(status)) {
            throw new ServiceException(
                    "Trạng thái nhiệm vụ không hợp lệ: " + status);
        }
    }

    // DS681: ten + mo ta nhiem vu la bat buoc o form tao
    // (addtaskForm.vue rules: tasktype/taskname/taskdescribe/
    // taskdeadline/taskregion deu required) nhung 3 duong tao --
    // save() countId "0" (phat hanh, status "1"), storage()
    // countId "0" (ban nhap, status "0"), inserttask() JSON --
    // deu ghi verbatim qua mapper insertask nen {} / thieu ten /
    // thieu mo ta tao dong rac khong ten, khong mo ta, khong
    // nguoi thuc hien. Fail-closed 400, chi guard DUONG TAO:
    // null/blank mot trong hai truong deu chan (cot nullable nen
    // DB khong chan). Deadline-null giu hop le theo DS305,
    // taskregion-null giu hop le theo DS88 (draft chua gan phong
    // kham); tasktype khong guard o day (DS381 BLOCKED, giu rieng).
    private static void checkTaskNameAndDescribeRequired(taskmanagement task) {
        if (task == null) {
            return;
        }
        if (StringUtils.isBlank(task.getTaskname())) {
            throw new ServiceException("Tên nhiệm vụ không được để trống");
        }
        if (StringUtils.isBlank(task.getTaskdescribe())) {
            throw new ServiceException("Mô tả nhiệm vụ không được để trống");
        }
    }

    private void checkTaskOwnership(String id) {
        if (id == null || id.isEmpty()) {
            return;
        }
        String tenantId = SessionUtils.getLoginTenantId();
        if (tenantId == null || tenantId.isEmpty() || "null".equals(tenantId)) {
            return;
        }
        taskmanagement old = taskmangementDao.getById(id);
        if (old != null && !tenantId.equals(old.getCompanyId())) {
            throw new ServiceException("Task không thuộc phòng khám hiện tại");
        }
    }

    // DS308: release/delete/updateaudit bao thanh cong lang (200 + code
    // 100, 0 dong doi) khi id thieu hoac khong ton tai -- Jackson chi
    // bind key "id" (chu thuong), key "ID" (ten truong that, cung la
    // key fastjson o duong multipart save/storage) bind thanh null;
    // checkTaskOwnership chi guard DONG task nen id null/ghost deu lot,
    // dao tra 0 dong ma van 200. Guard theo TON TAI (getById), khong
    // theo so dong affected: JDBC URL khong co CLIENT_FOUND_ROWS nen
    // update khong doi gia tri cung tra 0 dong (hop le, phai giu 200).
    private void checkTaskExistsForWrite(String id) {
        if (id == null || id.isEmpty()) {
            throw new ServiceException("Thiếu mã nhiệm vụ");
        }
        if (taskmangementDao.getById(id) == null) {
            throw new ServiceException("Không tìm thấy nhiệm vụ");
        }
    }

    @Transactional
    public int inserttask(taskmanagement task)  {
        checkTaskDeadlineNotPast(task); // DS305
        checkTaskNameAndDescribeRequired(task); // DS681
        checkTaskManagementTaskstatusValues(task); // DS459
        task.setID(IdGen.uuid());
        task.setCompanyId(SessionUtils.getUser().getCompany().getId());
        task.setCreatedBy(SessionUtils.getUserJson().getString("name"));
        task.setCreatedTime(new Date());
        task.setUpdatedBy(SessionUtils.getUserJson().getString("name"));
        task.setUpdatedTime(new Date());
        task.setDelFlag("0");
//        //Lưu tệp đã tải lên
//        List<SysFile> sysFiles = sysFileService.changeAndSaveSysFileList(fileIdUploads, task.getID());
//        if(sysFiles!=null&&sysFiles.size()>0){
//            task.setTaskaccessory(sysFiles.get(0).getId());
//        }
        return taskmangementDao.insertask(task);
    }

    public Page<taskmanagement> selecttasklist(gettaskrcvo rcvo){
        // Z3e: force tenant filter from session (DAO filter was commented out,
        // so any tenant listed every tenant's tasks). Empty session keeps
        // legacy behaviour, same pattern as Z1/Z2/Z3a-Z3d.
        String tenantId = SessionUtils.getLoginTenantId();
        if (tenantId != null && !tenantId.isEmpty() && !"null".equals(tenantId)) {
            rcvo.setCompanyId(tenantId);
        }
        // DS204: chan limit vuot tran 10000 / limit am / offset am
        // (PageRequest.MAX_PAGE_SIZE) — truoc day limit client di thang
        // vao LIMIT #{limit} o selecttasklist khong co guard nao.
        if (!rcvo.isValidLimit()) {
            throw new IllegalArgumentException("Invalid limit: " + rcvo.getLimit());
        }
        if (!rcvo.isValidOffset()) {
            throw new IllegalArgumentException("Invalid offset: " + rcvo.getOffset());
        }
        // DS201: escape LIKE wildcards in taskname (mirror DS200) —
        // "%" must match literally; same bean feeds total + list.
        rcvo.setTaskname(StringUtils.escapeLike(rcvo.getTaskname()));
        List<taskmanagement> listtotal=taskmangementDao.selecttasktotal(rcvo);
        int total=listtotal.size();
        List<taskmanagement> list=null;
        if(total>0){
            list=taskmangementDao.selecttasklist(rcvo);
        }
        if(!CollectionUtils.isEmpty(list)){
            for (taskmanagement taskmanagement : list) {
                List<taskexecutor> list1 = taskexecutorDao.list(taskmanagement.getID());
                taskmanagement.setTaskexecutors(list1);
            }
        }
        return new Page<>((long) total,list);
    }

    @Transactional
    public taskmanagement save(taskmanagement task,String[] deleteIds, MultipartFile[] fileIdUploads,String counId) throws IOException {
        // DS88: a "null" task NPEd at task.getID() below -> 400 (controller also guards).
        if (task == null) {
            throw new ServiceException("Thiếu thông tin tác vụ");
        }
        if(task.getID()!=null && !"".equals(task.getID())){
            taskmanagement storage = storage(task, fileIdUploads, deleteIds, counId);
            taskmanagement release = release(task);
            return release;
        }else {
            if(Objects.equals("0",counId)){
                checkTaskDeadlineNotPast(task); // DS305
                checkTaskNameAndDescribeRequired(task); // DS681
                task.setID(IdGen.uuid());
                // L3 (iteration 59): guard deleteIds truoc moi upload/xoa/ghi, mau K5/K7.
                // checkTaskOwnership chi guard DONG task, khong guard file; file dinh kem
                // co object_id = task id cua nhanh nay, file la -> 400 truoc moi ghi de
                // transaction rollback toan bo; file khong ton tai giu hanh vi cu (I1/R3).
                // Guard dat sau setID (id chi co sau setID) nhung truoc moi delete.
                if (null != deleteIds && deleteIds.length > 0) {
                    sysFileService.verifyDeleteIdsObjectIds(Arrays.asList(deleteIds),
                            Collections.singleton(task.getID()));
                }
                task.setCompanyId(SessionUtils.getUser().getCompany().getId());
                task.setCreatedBy(SessionUtils.getUserJson().getString("name"));
                task.setCreatedTime(new Date());
                task.setTaskstatus("1");//Đãphátphát hành
                task.setUpdatedBy(SessionUtils.getUserJson().getString("name"));
                task.setUpdatedTime(new Date());
                task.setDelFlag("0");
                int cutor=savetaskexecutor(task);//Thêm người thực hiện
                int fee=savefeedbacktable(task);//Thêm mớiphản hồi

                //Lưu tệp đã tải lên
                List<SysFile> sysFiles = sysFileService.changeAndSaveSysFileList(fileIdUploads, task.getID());
                if(sysFiles!=null&&sysFiles.size()>0){
                    task.setTaskaccessory(sysFiles.get(0).getId());
                }
                // Theo tệp đính kèmIDXóa thông tin tệp đính kèm
                if (null != deleteIds && deleteIds.length > 0) {
                    sysFileService.delete(deleteIds);
                }
                taskmangementDao.insertask(task);
                return task;
            }else {
                // Z3f: file attach targets an existing task, so check its owner.
                checkTaskOwnership(counId);
                taskmanagement byId = this.taskmangementDao.getById(counId);
                // DS88: a fake counId returns null -> byId.getID() NPEd below -> 400.
                if (byId == null) {
                    throw new ServiceException("Không tìm thấy tác vụ");
                }
                // L3 (iteration 59): guard deleteIds bang {byId id} truoc moi upload/xoa,
                // mau K5/K7 (xem nhanh tao moi o tren); nhanh attach nay da co
                // checkTaskOwnership cho DONG task nhung deleteIds van tran truoc day.
                if (null != deleteIds && deleteIds.length > 0) {
                    sysFileService.verifyDeleteIdsObjectIds(Arrays.asList(deleteIds),
                            Collections.singleton(byId.getID()));
                }
                //Lưu tệp đã tải lên
                List<SysFile> sysFiles = sysFileService.changeAndSaveSysFileList(fileIdUploads, byId.getID());
                if(sysFiles!=null&&sysFiles.size()>0){
                    task.setTaskaccessory(sysFiles.get(0).getId());
                }
                // Theo tệp đính kèmIDXóa thông tin tệp đính kèm
                if (null != deleteIds && deleteIds.length > 0) {
                    sysFileService.delete(deleteIds);
                }

                return byId;
            }
        }
    }

    @Transactional(readOnly = false)
    public int savetaskexecutor(taskmanagement task){
        int result=0;
        // DS88: a task without taskregion NPEd in the for loop below; a task
        // with no executing clinic is valid (draft), so treat null as empty.
        if (task.getTaskregion() == null) {
            return result;
        }
        for(String itme:task.getTaskregion()){
            taskexecutor cutor=new taskexecutor();
            cutor.setID(IdGen.uuid());
            cutor.setCompanyId(SessionUtils.getUser().getCompanyId());
            cutor.setCreatedBy(SessionUtils.getUserJson().getString("name"));
            cutor.setCreatedTime(new Date());
            cutor.setDelFlag("0");
            cutor.setTaskmanagementid(task.getID());
            cutor.setClinic_id(itme);
            result=taskmangementDao.savetaskexecutor(cutor);
        }
        return result;
    }

    /*
    Lấyphản hồitình hình
     */
    public List<feedbacktable> getfeedbacktable(gettaskrcvo rcvo){
        // Z3g: feedback rows are keyed only by taskmanagement_id, so any
        // permitted token could read another tenant's task feedback.
        // Reuse the Z3f ownership check: a foreign task fails closed
        // (ServiceException -> 400); a missing id or empty session keeps
        // legacy behaviour, same pattern as Z3a-Z3f.
        checkTaskOwnership(rcvo.getTaskmanagementid());
        return taskmangementDao.getfeedbacktable(rcvo);
    }

    /*
    Thêm mớiphản hồi
     */
    @Transactional(readOnly = false)
    public int savefeedbacktable(taskmanagement task){
        int result=0;
        // DS88: same null-region guard as savetaskexecutor (release() can
        // reach here with a task that has no region).
        if (task.getTaskregion() == null) {
            return result;
        }
        for(String itme:task.getTaskregion()) {
            feedbacktable fee = new feedbacktable();
            fee.setId(IdGen.uuid());
            fee.setTaskmanagementid(task.getID());
            fee.setCompanyId(itme);

            fee.setCreatedBy(task.getCreatedBy());
            fee.setCreatedTime(new Date());
            fee.setUpdatedBy(task.getCreatedBy());
            fee.setUpdatedTime(new Date());
            fee.setDelFlag("0");
            fee.setExecuteschedule("0");
            fee.setAuditType("0");
            result=taskmangementDao.savefeedbacktable(fee);
        }
        return result;
    }

    /*
    tác vụxét duyệt
     */
    // Z3f: updateaudit had no @Transactional override, so it inherited the
    // class-level readOnly=true and every legitimate audit failed with a
    // read-only-connection 500; the foreign-row guard above runs first.
    @Transactional
    public int updateaudit(taskmanagement task){
        checkTaskExistsForWrite(task.getID()); // DS308
        checkTaskOwnership(task.getID());
        task.setUpdatedBy(SessionUtils.getUser().getUpdateBy());
        task.setUpdatedTime(new Date());
        task.setTaskstatus("1");
        return taskmangementDao.updateaudit(task);
    }



    /**
     * Lấyvăn bảnhồ sơdanh mục của câyhìnhcấu trúc
     */

    public List<Sysusertreeentity> getusertree(gettaskrcvo gettaskrcvo) {
//        QueryWrapper<FileCatalog> wrapper = new QueryWrapper<>();
//        wrapper.eq("panels_id", panelsId);
        // Z3g: the SQL builds the sibling tree from the BODY companyId, so
        // any permitted token could list another tenant group's companies.
        // Force the session tenant (Z3e pattern); the legitimate caller
        // (addtaskForm) already sends currentUser.company.id, so its tree
        // is unchanged. Empty session keeps legacy behaviour.
        String tenantId = SessionUtils.getLoginTenantId();
        if (tenantId != null && !tenantId.isEmpty() && !"null".equals(tenantId)) {
            gettaskrcvo.setCompanyId(tenantId);
        }
        gettaskrcvo rcvo=new gettaskrcvo();
        rcvo.setCompanyId(gettaskrcvo.getCompanyId());
        List<Sysusertreeentity> fileCatalogs = taskmangementDao.getusertree(rcvo);
        // AA2: a tenant whose parent_id is NULL (or with no sibling rows)
        // yields an empty list; the old get(0) crashed with 500. An empty
        // tree is the correct answer, not an exception.
        if (fileCatalogs == null || fileCatalogs.isEmpty()) {
            return new ArrayList<>();
        }
        List<Sysusertreeentity> tree = createTree(fileCatalogs, fileCatalogs.get(0).getPatid());
        return tree;
    }

    /**
     * Đệ quy xây dựng cấu trúc cây (thuật toán)
     * @param lists
     * @param pid
     */
    private List<Sysusertreeentity> createTree(List<Sysusertreeentity> lists, String pid) {
        List<Sysusertreeentity> tree = new ArrayList<>();
        for (Sysusertreeentity catelog : lists) {
            // AA2: patid/id are Strings from the DB (distinct objects), so
            // == compared references and children were always empty. Use
            // null-safe value equality; a null patid matches a null pid.
            if (Objects.equals(catelog.getPatid(), pid)) {
                catelog.setChildren(createTree(lists,catelog.getId()));
                tree.add(catelog);
            }
        }
        return tree;
    }

    @Transactional
    public taskmanagement storage(taskmanagement task, MultipartFile[] fileIdUploads,String[] deleteIds,String countId) throws IOException {
        // DS88: same null-task guard as save() (controller also guards).
        if (task == null) {
            throw new ServiceException("Thiếu thông tin tác vụ");
        }
        // DS305: chi guard khi that su ghi dong (countId "0"); nhanh
        // attach file (countId != "0") khong ghi dong task.
        if ("0".equals(countId)) {
            checkTaskDeadlineNotPast(task);
        }



        if(task.getID()!=null&&!"".equals(task.getID())){
            if("0".equals(countId)){
                // Z3f: update branch rewrites the task row + its executors.
                checkTaskOwnership(task.getID());
                // DS780: ghost id passed checkTaskOwnership (stored row
                // null -> pass) and updatetaskexecutor() below deleted 0
                // executors then savetaskexecutor() INSERTED executor
                // rows for the ghost task id (orphan taskexecutor rows,
                // probe C1: 200 + 1 row, no taskmanagement row). The
                // update branch only ever rewrites an existing task
                // (new tasks take the blank-ID branch), so require the
                // row to exist first, same guard as delete()/release()
                // (DS308 checkTaskExistsForWrite).
                checkTaskExistsForWrite(task.getID());
                // DS682: DS681 chi guard DUONG TAO; duong update nay ghi
                // verbatim qua mapper `update` (SET taskname/taskdescribe
                // khong <if>) nen {} / thieu ten / thieu mo ta xoa trang
                // dong da luu (ID-only -> NULL). Form sua addtaskForm.vue
                // rules bat buoc ca hai truong va gui full form nen blank
                // khong bao gio di qua UI; fail-closed 400 nhu DS681.
                // Nhanh attach (countId != "0") khong ghi dong task nen
                // khong guard, cung ly luan DS305/DS681.
                checkTaskNameAndDescribeRequired(task);
                // L3 (iteration 59): guard deleteIds bang {task id} truoc moi upload/xoa,
                // mau K5/K7; checkTaskOwnership chi guard DONG task, khong guard file.
                if (null != deleteIds && deleteIds.length > 0) {
                    sysFileService.verifyDeleteIdsObjectIds(Arrays.asList(deleteIds),
                            Collections.singleton(task.getID()));
                }
                //Lưu tệp đã tải lên
                if(null!=fileIdUploads && fileIdUploads.length>0){
                    List<SysFile> sysFiles = sysFileService.changeAndSaveSysFileList(fileIdUploads, task.getID());
                    if(sysFiles!=null&&sysFiles.size()>0){
                        task.setTaskaccessory(sysFiles.get(0).getId());
                    }
                }
                // Theo tệp đính kèmIDXóa thông tin tệp đính kèm
                if (null != deleteIds && deleteIds.length > 0) {
                    sysFileService.delete(deleteIds);
                }

                task.setUpdatedBy(SessionUtils.getUserJson().getString("name"));
                task.setUpdatedTime(new Date());
                int cutor=updatetaskexecutor(task);//Thêm người thực hiện
                taskmangementDao.update(task);
                return task;
            }else {
                // Z3f: file attach targets an existing task, so check its owner.
                checkTaskOwnership(countId);
                taskmanagement byId = this.taskmangementDao.getById(countId);
                // DS88: a fake countId returns null -> byId.getID() NPEd below -> 400.
                if (byId == null) {
                    throw new ServiceException("Không tìm thấy tác vụ");
                }
                // L3 (iteration 59): guard deleteIds bang {byId id} truoc moi upload/xoa,
                // mau K5/K7 (nhanh attach da co checkTaskOwnership cho DONG task).
                if (null != deleteIds && deleteIds.length > 0) {
                    sysFileService.verifyDeleteIdsObjectIds(Arrays.asList(deleteIds),
                            Collections.singleton(byId.getID()));
                }
                //Lưu tệp đã tải lên
                if(null!=fileIdUploads && fileIdUploads.length>0){
                    List<SysFile> sysFiles = sysFileService.changeAndSaveSysFileList(fileIdUploads, byId.getID());
                    if(sysFiles!=null&&sysFiles.size()>0){
                        task.setTaskaccessory(sysFiles.get(0).getId());
                    }
                }
                // Theo tệp đính kèmIDXóa thông tin tệp đính kèm
                if (null != deleteIds && deleteIds.length > 0) {
                    sysFileService.delete(deleteIds);
                }
                return byId;
            }

       }else {
           if(Objects.equals("0",countId)){
               checkTaskNameAndDescribeRequired(task); // DS681
               task.setID(IdGen.uuid());
               // L3 (iteration 59): guard deleteIds bang {task id vua sinh} truoc moi
               // upload/xoa/ghi, mau K5/K7; guard dat sau setID nhung truoc moi delete.
               if (null != deleteIds && deleteIds.length > 0) {
                   sysFileService.verifyDeleteIdsObjectIds(Arrays.asList(deleteIds),
                           Collections.singleton(task.getID()));
               }
               //Lưu tệp đã tải lên
               if(null!=fileIdUploads && fileIdUploads.length>0){
                   List<SysFile> sysFiles = sysFileService.changeAndSaveSysFileList(fileIdUploads, task.getID());
                   if(sysFiles!=null&&sysFiles.size()>0){
                       task.setTaskaccessory(sysFiles.get(0).getId());
                   }
               }
               // Theo tệp đính kèmIDXóa thông tin tệp đính kèm
               if (null != deleteIds && deleteIds.length > 0) {
                   sysFileService.delete(deleteIds);
               }
               task.setCompanyId(SessionUtils.getUser().getCompany().getId());
               task.setCreatedBy(SessionUtils.getUserJson().getString("name"));
               task.setCreatedTime(new Date());
             //  task.setTaskstatus("0");//chờhành nghề dòng
               task.setUpdatedBy(SessionUtils.getUserJson().getString("name"));
               task.setUpdatedTime(new Date());
               task.setDelFlag("0");
               task.setTaskstatus("0");  //tạm giờLưu
               int cutor=savetaskexecutor(task);//Thêm người thực hiện
               taskmangementDao.insertask(task);
               return task;
           }else {
               // Z3f: file attach targets an existing task, so check its owner.
               checkTaskOwnership(countId);
               taskmanagement byId = this.taskmangementDao.getById(countId);
               // DS88: a fake countId returns null -> byId.getID() NPEd below -> 400.
               if (byId == null) {
                   throw new ServiceException("Không tìm thấy tác vụ");
               }
               // L3 (iteration 59): guard deleteIds bang {byId id} truoc moi upload/xoa,
               // mau K5/K7 (nhanh attach da co checkTaskOwnership cho DONG task).
               if (null != deleteIds && deleteIds.length > 0) {
                   sysFileService.verifyDeleteIdsObjectIds(Arrays.asList(deleteIds),
                           Collections.singleton(byId.getID()));
               }
               //Lưu tệp đã tải lên
               if(null!=fileIdUploads && fileIdUploads.length>0){
                   List<SysFile> sysFiles = sysFileService.changeAndSaveSysFileList(fileIdUploads, byId.getID());
                   if(sysFiles!=null&&sysFiles.size()>0){
                       task.setTaskaccessory(sysFiles.get(0).getId());
                   }
               }
               // Theo tệp đính kèmIDXóa thông tin tệp đính kèm
               if (null != deleteIds && deleteIds.length > 0) {
                   sysFileService.delete(deleteIds);
               }
               return byId;
           }
       }



    }

    private int updatetaskexecutor(taskmanagement task) {
        //trướcXóaliên kếtchỉ định của Phòng khám
        taskexecutorDao.delete(task);

        //XóaxongsauLạiThêm
        return savetaskexecutor(task);//Thêm người thực hiện
    }

    /**
     * tác vụSửaLưusautrực tiếpphátphát hành
     * @param taskmanagement
     * @return
     */
    @Transactional
    public taskmanagement release(taskmanagement taskmanagement) {
        checkTaskExistsForWrite(taskmanagement.getID()); // DS308
        checkTaskOwnership(taskmanagement.getID());
        int i =this.taskmangementDao.release(taskmanagement);
        if(i>0){
            //tác vụphátphát hành
            List<taskexecutor> list = taskexecutorDao.list(taskmanagement.getID());

            List<String> list1 = new ArrayList<>();

            for (taskexecutor taskexecutor : list) {
                list1.add(taskexecutor.getCompany().getId());
            }
           // list.stream().forEach(item->list1.add(item.getClinic_id()));

            taskmanagement.setTaskregion(list1);

            savefeedbacktable(taskmanagement);


            return taskmanagement;
        }
        return null;
    }

    @Transactional
    public taskmanagement delete(taskmanagement taskmanagement) {
        checkTaskExistsForWrite(taskmanagement.getID()); // DS308
        checkTaskOwnership(taskmanagement.getID());
        int i = taskmangementDao.delete(taskmanagement);

        if(i>0){
            return taskmanagement;
        }
        return null;
    }

}
