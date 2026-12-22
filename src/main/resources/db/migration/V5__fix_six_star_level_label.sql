-- 险地关卡（stage_id 以 #s 结尾）曾被误标为“标准”。地图同步按 sha 跳过已入库的行，存量数据需在此修正。
UPDATE ark_level
SET cat_three = replace(cat_three, '（标准）', '（险地）')
WHERE cat_one = '主题曲'
  AND stage_id LIKE '%#s'
  AND cat_three LIKE '%（标准）';
