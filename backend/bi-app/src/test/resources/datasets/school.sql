-- 选数据集留出库：培训学校。功能实现之前写定，运行后不得修改。
create table edu_campus (
  campus_id int primary key comment '校区ID',
  campus_name varchar(40) comment '校区名称',
  city varchar(20) comment '城市'
);
comment on table edu_campus is '校区资料表';
create table edu_course (
  course_id int primary key comment '课程ID',
  course_name varchar(40) comment '课程名称',
  subject varchar(20) comment '学科'
);
comment on table edu_course is '课程资料表';
create table edu_teacher (
  teacher_id int primary key comment '老师ID',
  teacher_name varchar(20) comment '老师姓名',
  title varchar(20) comment '职称'
);
comment on table edu_teacher is '老师资料表';
create table edu_enroll (
  enroll_no varchar(20) primary key comment '报名单号',
  campus_id int comment '校区ID',
  course_id int comment '课程ID',
  enroll_date date comment '报名日期',
  source varchar(20) comment '来源渠道',
  lessons int comment '课时数（节）',
  pay_amount decimal(12,2) comment '实付金额（元）',
  discount_amount decimal(12,2) comment '优惠金额（元）',
  foreign key (campus_id) references edu_campus(campus_id),
  foreign key (course_id) references edu_course(course_id)
);
comment on table edu_enroll is '报名订单';
create table edu_refund (
  refund_no varchar(20) primary key comment '退费单号',
  campus_id int comment '校区ID',
  course_id int comment '课程ID',
  refund_date date comment '退费日期',
  reason varchar(20) comment '退费原因',
  lessons int comment '课时数（节）',
  refund_amount decimal(12,2) comment '退费金额（元）',
  fee decimal(12,2) comment '手续费（元）',
  foreign key (campus_id) references edu_campus(campus_id),
  foreign key (course_id) references edu_course(course_id)
);
comment on table edu_refund is '退费申请';
create table edu_class (
  class_id int primary key comment '上课记录ID',
  campus_id int comment '校区ID',
  course_id int comment '课程ID',
  teacher_id int comment '老师ID',
  class_date date comment '上课日期',
  period varchar(10) comment '上课时段',
  lessons int comment '课时数（节）',
  students int comment '学员人次（人次）',
  revenue decimal(12,2) comment '确认收入（元）',
  foreign key (campus_id) references edu_campus(campus_id),
  foreign key (course_id) references edu_course(course_id),
  foreign key (teacher_id) references edu_teacher(teacher_id)
);
comment on table edu_class is '上课记录';
create table edu_trial (
  trial_id int primary key comment '试听ID',
  campus_id int comment '校区ID',
  course_id int comment '课程ID',
  trial_date date comment '试听日期',
  source varchar(20) comment '来源渠道',
  students int comment '学员人次（人次）',
  deals int comment '成交人数（人）',
  foreign key (campus_id) references edu_campus(campus_id),
  foreign key (course_id) references edu_course(course_id)
);
comment on table edu_trial is '试听登记';
create table edu_ads (
  ad_id int primary key comment '投放ID',
  campus_id int comment '校区ID',
  ad_date date comment '投放日期',
  platform varchar(20) comment '投放平台',
  cost decimal(12,2) comment '费用金额（元）',
  clicks int comment '点击量（次）',
  leads int comment '留资人数（人）',
  foreign key (campus_id) references edu_campus(campus_id)
);
comment on table edu_ads is '广告投放';
create table edu_expense (
  expense_id int primary key comment '费用ID',
  campus_id int comment '校区ID',
  expense_date date comment '费用日期',
  expense_type varchar(20) comment '费用类型',
  payer varchar(20) comment '付款方式',
  cost decimal(12,2) comment '费用金额（元）',
  fee decimal(12,2) comment '手续费（元）',
  foreign key (campus_id) references edu_campus(campus_id)
);
comment on table edu_expense is '校区开支';
insert into edu_campus select x, array['光谷','徐东','汉口','五一','岳麓','红谷滩','八一','滨湖'][x] || '校区', array['武汉','武汉','武汉','长沙','长沙','南昌','南昌','合肥'][x] from system_range(1, 8) as n(x);
insert into edu_course select x, array['少儿编程','机器人搭建','创意美术','硬笔书法','英语口语','英语阅读','数学思维','奥数提高','钢琴入门','架子鼓'][x], array['编程','编程','美术','美术','英语','英语','数学','数学','音乐','音乐'][x] from system_range(1, 10) as n(x);
insert into edu_teacher select x, array['周敏','吴涛','郑洁','冯磊','陈晨','褚琳','卫东','蒋丽','沈强','韩雪','杨帆','朱颖'][x], array['初级教师','中级教师','高级教师'][mod(x * 2, 3) + 1] from system_range(1, 12) as n(x);
insert into edu_enroll select 'BM' || lpad(x, 7, '0'), mod(x * 5 + x / 7, 8) + 1, mod(x * 3 + x / 11, 10) + 1, dateadd(day, -mod(x * 17, 440) - 1, date '2026-12-15'), array['地推','转介绍','线上投放','自然到访'][mod(x * 3 + x / 9, 4) + 1], 12 * (1 + mod(x * 7, 6)), 1800 + mod(x * 173, 7600) + mod(x, 7) * 1.7, mod(x * 41, 600) from system_range(1, 3600) as n(x);
insert into edu_refund select 'TF' || lpad(x, 7, '0'), mod(x * 3 + x / 5, 8) + 1, mod(x * 7 + x / 3, 10) + 1, dateadd(day, -mod(x * 13, 440) - 1, date '2026-12-15'), array['搬家','时间冲突','效果不满意','身体原因'][mod(x * 3 + x / 7, 4) + 1], 4 + mod(x * 11, 30), 400 + mod(x * 127, 4200) + mod(x, 5) * 2.3, mod(x * 7, 90) from system_range(1, 900) as n(x);
insert into edu_class select x, mod(x * 7 + x / 13, 8) + 1, mod(x * 3 + x / 17, 10) + 1, mod(x * 5 + x / 9, 12) + 1, dateadd(day, -mod(x * 19, 440) - 1, date '2026-12-15'), array['上午','下午','晚上'][mod(x * 2 + x / 5, 3) + 1], 1 + mod(x, 3), 3 + mod(x * 7, 15), 260 + mod(x * 101, 1900) + mod(x, 9) * 1.1 from system_range(1, 7000) as n(x);
insert into edu_trial select x, mod(x * 5 + x / 3, 8) + 1, mod(x * 7 + x / 6, 10) + 1, dateadd(day, -mod(x * 11, 440) - 1, date '2026-12-15'), array['地推','转介绍','线上投放','自然到访'][mod(x * 5 + x / 7, 4) + 1], 2 + mod(x * 3, 9), mod(x * 5, 4) from system_range(1, 2400) as n(x);
insert into edu_ads select x, mod(x * 3 + x / 8, 8) + 1, dateadd(day, -mod(x * 7, 440) - 1, date '2026-12-15'), array['抖音','微信','小红书'][mod(x * 2 + x / 3, 3) + 1], 150 + mod(x * 83, 2600) + mod(x, 4) * 3.1, 40 + mod(x * 59, 1500), mod(x * 13, 45) from system_range(1, 2000) as n(x);
insert into edu_expense select x, mod(x * 5 + x / 4, 8) + 1, dateadd(day, -mod(x * 9 + x / 440, 440) - 1, date '2026-12-15'), array['房租','水电','物料','活动'][mod(x * 3 + x / 5, 4) + 1], array['对公转账','现金','信用卡'][mod(x * 2 + x / 9, 3) + 1], 90 + mod(x * 149, 5200) + mod(x, 6) * 1.9, mod(x * 5, 35) from system_range(1, 1600) as n(x);
create schema gold;
create view gold.e as select t.*, t.enroll_date d, h.campus_name, h.city, c.course_name, c.subject from public.edu_enroll t join public.edu_campus h on h.campus_id = t.campus_id join public.edu_course c on c.course_id = t.course_id;
create view gold.r as select t.*, t.refund_date d, h.campus_name, h.city, c.course_name, c.subject from public.edu_refund t join public.edu_campus h on h.campus_id = t.campus_id join public.edu_course c on c.course_id = t.course_id;
create view gold.k as select t.*, t.class_date d, h.campus_name, h.city, c.course_name, c.subject, w.teacher_name, w.title from public.edu_class t join public.edu_campus h on h.campus_id = t.campus_id join public.edu_course c on c.course_id = t.course_id join public.edu_teacher w on w.teacher_id = t.teacher_id;
create view gold.t as select t.*, t.trial_date d, h.campus_name, h.city, c.course_name, c.subject from public.edu_trial t join public.edu_campus h on h.campus_id = t.campus_id join public.edu_course c on c.course_id = t.course_id;
create view gold.a as select t.*, t.ad_date d, h.campus_name, h.city from public.edu_ads t join public.edu_campus h on h.campus_id = t.campus_id;
create view gold.x as select t.*, t.expense_date d, h.campus_name, h.city from public.edu_expense t join public.edu_campus h on h.campus_id = t.campus_id;
