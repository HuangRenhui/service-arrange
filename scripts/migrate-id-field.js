/*
 * 旧版主键结构迁移脚本（Spring Data MongoDB 2.1 -> 3.4）
 *
 * 背景：旧版允许 @Id @Field("id") 把主键写入文档的 id 字段，_id 由 MongoDB 自动生成 ObjectId；
 *       3.4 起 @Id 强制映射 _id，必须让 _id 等于业务 id，否则按 id 的查询会全部落空。
 *
 * 执行方式（必须停机执行，并先备份）：
 *   mongosh "mongodb://user:pass@host:27017/servicearrange?authSource=admin" scripts/migrate-id-field.js
 *
 * 说明：
 *   - 会为每条旧文档重新插入一条 _id=业务id 的文档，再删除旧文档（_id 不可原地修改）。
 *   - 若目标 _id 已存在（历史重复数据），该条会跳过并打印冲突，需要人工处理。
 *   - 迁移后 id 字段会保留（3.x 读取时忽略，不影响功能）。
 */

const collections = [
  "SERVEA_INST",
  "SERVEA_TASK",
  "SERVEA_PLAN",
  "SERVEA_PLAN_VERSION",
  "SERVEA_PLAN_SCHEDULE",
  "SERVEA_INST_LOG",
  "REGISTER_INFO"
];

for (const name of collections) {
  const coll = db.getCollection(name);
  const exists = db.getCollectionNames().indexOf(name) >= 0;
  if (!exists) {
    print(name + ": 集合不存在，跳过");
    continue;
  }
  let migrated = 0;
  let conflict = 0;
  coll.find({ id: { $exists: true }, $expr: { $ne: [{ $type: "$_id" }, "string"] } }).forEach(function (doc) {
    const oldId = doc._id;
    const newDoc = Object.assign({}, doc);
    delete newDoc._id;
    newDoc._id = doc.id;
    try {
      coll.insertOne(newDoc);
      coll.deleteOne({ _id: oldId });
      migrated++;
    } catch (e) {
      conflict++;
      print("冲突跳过 " + name + " _id=" + oldId + "：" + e.message);
    }
  });
  print(name + ": 迁移 " + migrated + " 条，冲突 " + conflict + " 条");
}

print("主键迁移完成。请重启应用，应用会再次校验；若仍有冲突数据需人工处理。");
