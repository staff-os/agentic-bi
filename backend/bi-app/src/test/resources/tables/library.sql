-- 单表问数留出库：公共图书馆。借阅登记、设备维护是宽表，活动登记关联场地资料。
create table lb_room (
  room_id int primary key comment '场地ID',
  room_name varchar(40) comment '场地名称',
  floor_area varchar(20) comment '所在区域'
);
comment on table lb_room is '场地资料表';
create table lb_loan (
  loan_no varchar(20) primary key comment '借阅单号',
  loan_date date comment '借阅日期',
  branch varchar(20) comment '分馆',
  book_class varchar(20) comment '图书分类',
  reader_type varchar(20) comment '读者类型',
  channel varchar(20) comment '借阅方式',
  copies int comment '借出册数（册）',
  loan_days int comment '借阅天数（天）',
  fine decimal(10,2) comment '逾期费用（元）'
);
comment on table lb_loan is '借阅登记';
create table lb_repair (
  repair_no varchar(20) primary key comment '维护单号',
  repair_date date comment '维护日期',
  branch varchar(20) comment '分馆',
  device varchar(20) comment '设备类型',
  vendor varchar(40) comment '维护单位',
  cost decimal(10,2) comment '维护费用（元）',
  downtime decimal(8,1) comment '停用时长（小时）'
);
comment on table lb_repair is '设备维护单';
create table lb_event (
  event_no varchar(20) primary key comment '活动编号',
  room_id int comment '场地ID',
  event_date date comment '活动日期',
  event_type varchar(20) comment '活动类型',
  host varchar(20) comment '主办部门',
  visits int comment '到场人次（人次）',
  budget decimal(12,2) comment '活动经费（元）',
  foreign key (room_id) references lb_room(room_id)
);
comment on table lb_event is '活动登记';
insert into lb_room select x, array['报告厅','多功能厅','亲子阅览室','创客空间','展览厅','研讨室'][x], array['东区','东区','西区','西区','中庭','中庭'][x] from system_range(1, 6) as n(x);
insert into lb_loan select 'JY' || lpad(x, 7, '0'), dateadd(day, -mod(x * 17, 440) - 1, date '2026-12-15'), array['总馆','滨江分馆','大学城分馆','老城分馆','开发区分馆'][mod(x * 3 + x / 7, 5) + 1], array['文学','少儿','科技','历史','艺术'][mod(x * 7 + x / 3, 5) + 1], array['成人','学生','老年','少儿读者'][mod(x * 5 + x / 9, 4) + 1], array['自助借还机','人工柜台','网上预约'][mod(x * 2 + x / 11, 3) + 1], 1 + mod(x * 7, 8), 5 + mod(x * 11, 40), mod(x * 13, 60) * 0.5 from system_range(1, 5200) as n(x);
insert into lb_repair select 'WH' || lpad(x, 6, '0'), dateadd(day, -mod(x * 13, 440) - 1, date '2026-12-15'), array['总馆','滨江分馆','大学城分馆','老城分馆','开发区分馆'][mod(x * 7 + x / 5, 5) + 1], array['自助借还机','空调','电梯','安检门'][mod(x * 5 + x / 7, 4) + 1], array['蓝海科技','中鑫机电','安诺电梯'][mod(x * 2 + x / 9, 3) + 1], 120 + mod(x * 173, 4600) + mod(x, 7) * 1.1, 1 + mod(x * 3, 40) * 0.5 from system_range(1, 1500) as n(x);
insert into lb_event select 'HD' || lpad(x, 6, '0'), mod(x * 5 + x / 7, 6) + 1, dateadd(day, -mod(x * 11, 440) - 1, date '2026-12-15'), array['讲座','展览','亲子活动','读书会'][mod(x * 3 + x / 5, 4) + 1], array['活动部','少儿部','技术部'][mod(x * 2 + x / 7, 3) + 1], 8 + mod(x * 31, 190), 300 + mod(x * 127, 5200) + mod(x, 5) * 2.4 from system_range(1, 1700) as n(x);
create schema gold;
create view gold.l as select t.*, t.loan_date d from public.lb_loan t;
create view gold.r as select t.*, t.repair_date d from public.lb_repair t;
create view gold.e as select t.*, t.event_date d, m.room_name, m.floor_area from public.lb_event t join public.lb_room m on m.room_id = t.room_id;
