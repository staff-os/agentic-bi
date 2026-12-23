-- 盲测库二：门诊与药房。没有声明外键，部分列没有注释。
create table dim_dept (
  dept_code varchar(10) primary key comment '科室编码',
  dept_name varchar(20) comment '科室名称',
  campus varchar(20) comment '院区'
);
comment on table dim_dept is '科室';
create table dim_doctor (
  doctor_id int primary key comment '医生ID',
  doctor_name varchar(20) comment '医生姓名',
  doctor_title varchar(20) comment '职称'
);
comment on table dim_doctor is '医生';
create table dim_drug (
  drug_code varchar(20) primary key comment '药品编码',
  drug_name varchar(40) comment '药品名称',
  drug_class varchar(20) comment '药品分类'
);
comment on table dim_drug is '药品目录';
create table opd_visit (
  visit_id int primary key comment '就诊流水号',
  patient_id int comment '患者ID',
  dept_code varchar(10) comment '科室编码',
  doctor_id int comment '医生ID',
  visit_date date comment '就诊日期',
  visit_type varchar(10) comment '就诊类型',
  insurance_type varchar(20) comment '医保类型',
  total_fee decimal(10,2) comment '总费用（元）',
  drug_fee decimal(10,2),
  exam_fee decimal(10,2) comment '检查费（元）',
  self_pay_amount decimal(10,2) comment '自付金额（元）',
  wait_minutes int comment '候诊时长（分钟）'
);
comment on table opd_visit is '门诊就诊记录';
create table pharmacy_sale (
  sale_id int primary key,
  drug_code varchar(20),
  dept_code varchar(10),
  sale_date date,
  qty int comment '发药数量（盒）',
  amount decimal(10,2) comment '发药金额（元）'
);
comment on table pharmacy_sale is '药房发药';
insert into dim_dept select 'KS' || lpad(x, 2, '0'), array['心内科','骨科','儿科','眼科','皮肤科','神经内科','妇产科','急诊科'][x],
  array['本部','本部','东院区','本部','东院区','东院区','西院区','西院区'][x] from system_range(1, 8) as n(x);
insert into dim_doctor select x, array['王建国','李秀英','张伟','刘洋','陈静','杨帆','赵敏','黄磊','周涛','吴倩','徐明','孙丽','胡军','朱琳','高峰','林娜'][x],
  array['主任医师','副主任医师','主治医师','住院医师'][mod(x, 4) + 1] from system_range(1, 16) as n(x);
insert into dim_drug select 'YP' || lpad(x, 4, '0'), array['阿莫西林胶囊','布洛芬缓释片','阿司匹林肠溶片','二甲双胍片','氯雷他定片','头孢克肟颗粒','硝苯地平控释片','奥美拉唑胶囊','维生素C片','左氧氟沙星滴眼液'][x],
  array['抗生素','解热镇痛','心血管','降糖药','抗过敏','抗生素','心血管','消化系统','维生素','抗生素'][x] from system_range(1, 10) as n(x);
insert into opd_visit select x, mod(x * 29, 700) + 1, 'KS' || lpad(mod(x * 5, 8) + 1, 2, '0'), mod(x * 5, 8) + 1 + 8 * mod(x / 8, 2),
  dateadd(day, -mod(x * 17, 450) - 1, date '2026-12-15'),
  array['初诊','复诊'][case when mod(x * 7, 5) < 2 then 1 else 2 end],
  array['职工医保','居民医保','自费'][mod(x * 11 + x / 13, 3) + 1],
  120 + mod(x * 41, 600), 40 + mod(x * 23, 80), 20 + mod(x * 13, 50),
  30 + mod(x * 19, 80) * case when mod(x * 5, 8) + 1 = 3 then 1 + 0.4 * greatest(0, month(dateadd(day, -mod(x * 17, 450) - 1, date '2026-12-15')) - 8) else 1 end,
  5 + mod(x * 31, 70) from system_range(1, 7000) as n(x);
insert into pharmacy_sale select x, 'YP' || lpad(mod(x * 7, 10) + 1, 4, '0'), 'KS' || lpad(mod(x * 3 + x / 8, 8) + 1, 2, '0'),
  dateadd(day, -mod(x * 19, 450) - 1, date '2026-12-15'), 1 + mod(x * 13, 6), 8 + mod(x * 59, 160) from system_range(1, 6000) as n(x);
create schema gold;
create view gold.v as select t.*, t.visit_date d, p.dept_name, p.campus, r.doctor_name, r.doctor_title from public.opd_visit t join public.dim_dept p on p.dept_code = t.dept_code join public.dim_doctor r on r.doctor_id = t.doctor_id;
create view gold.p as select t.*, t.sale_date d, p.dept_name, p.campus, r.drug_name, r.drug_class from public.pharmacy_sale t join public.dim_dept p on p.dept_code = t.dept_code join public.dim_drug r on r.drug_code = t.drug_code;
