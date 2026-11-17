/* ===== 后端接口层 =====
 * 职责：统一封装与后端的交互。
 *
 * 策略：
 *   - 后端已实现，直接调用：/plan/*（流程模型 CRUD 与发布）、/inst/run/or/getResult/{planId}、
 *     /inst/list、/inst/detail、/inst/resume、/inst/cancel、/instlog/list、/health、/registerOperator/*；
 *   - 后端未实现的能力（算子复用注册 /operator/register、执行环境 /env/*）按「建议契约」写好方法，
 *     当前走本地 Store 兜底；后端就绪后把对应 REMOTE 开关打开即可切换；
 *   - apiBase（「接口设置」）非空即走远程，请求失败自动回退本地 Store 并标记 local: true。
 *
 * 契约详见 docs/05-REST接口说明.md：§2 运行实例、§3 流程模型、§4 实例查询与干预、§5 实例日志、
 * §11 前端对接清单、§12 统一返回结构。
 */
(function (global) {
  'use strict';

  /* 远程能力开关：后端接口就绪后逐个置为 true */
  var REMOTE = {
    instance: false,
    run: false,
    log: false,
    operator: false      // 算子已实现后端接口，但字段模型不同，先本地兜底
  };

  function base() {
    var s = Store.getSettings();
    return (s.apiBase || '').replace(/\/+$/, '');
  }
  function url(path) { return base() + path; }

  function request(path, options, timeoutMs) {
    var opt = options || {};
    /* 生产开启 security.api-key 后所有接口都要求鉴权，统一在此注入，避免逐个调用点遗漏 */
    var apiKey = (Store.getSettings().apiKey || '').trim();
    if (apiKey) {
      var headers = new Headers(opt.headers || {});
      if (!headers.has('X-API-Key')) headers.set('X-API-Key', apiKey);
      opt.headers = headers;
    }
    var ctrl = (typeof AbortController !== 'undefined') ? new AbortController() : null;
    if (ctrl) opt.signal = ctrl.signal;
    var timer = setTimeout(function () { if (ctrl) ctrl.abort(); }, timeoutMs || 15000);
    return fetch(url(path), opt).then(function (res) {
      clearTimeout(timer);
      /* 列表接口用响应头回传总数，供翻页拉全量 */
      var totalHeader = null;
      try { totalHeader = res.headers.get('X-Total-Count'); } catch (e) { totalHeader = null; }
      var totalCount = totalHeader === null ? null : parseInt(totalHeader, 10);
      return res.text().then(function (text) {
        var body;
        try { body = text ? JSON.parse(text) : null; } catch (e) { body = text; }
        var msg;
        if (body && typeof body === 'object' && body.code !== undefined && Object.prototype.hasOwnProperty.call(body, 'data')) {
          msg = body.msg;
          return { ok: res.ok && body.code >= 200 && body.code < 400, status: res.status, body: body.data, msg: msg, raw: body, total: totalCount };
        }
        return { ok: res.ok, status: res.status, body: body, total: totalCount };
      });
    }, function (err) { clearTimeout(timer); throw err; });
  }

  /**
   * 分页拉全量：后端列表接口默认每页 50 条、上限 200，超过会被静默截断；
   * 这里按 X-Total-Count 循环翻页，保证前端拿到完整列表（20 页上限防止异常数据导致死循环）。
   *
   * @param {string} path   请求路径，可已带 query
   * @param {object} options fetch 选项
   * @param {number} size   每页条数（后端上限 200）
   */
  function requestAll(path, options, size) {
    var pageSize = Math.min(200, Math.max(1, size || 200));
    var sep = path.indexOf('?') >= 0 ? '&' : '?';
    var all = [];
    function step(page) {
      return request(path + sep + 'page=' + page + '&size=' + pageSize, options).then(function (res) {
        if (!res.ok) return res;
        var list = res.body || [];
        all = all.concat(list);
        var total = typeof res.total === 'number' && !isNaN(res.total) ? res.total : null;
        if (total === null || all.length >= total || list.length === 0 || page >= 20) {
          return { ok: true, status: res.status, body: all, total: all.length };
        }
        return step(page + 1);
      });
    }
    return step(1);
  }

  function useRemote() {
    return !!base();
  }

  function planToInstance(p) {
    if (!p) return null;
    var dsl = p.dsl;
    if (typeof dsl === 'string') {
      try { dsl = JSON.parse(dsl); } catch (e) { dsl = { cells: [], groups: [] }; }
    }
    var model = Store.fromDSL(dsl || { cells: [], groups: [] });
    return {
      id: p.id,
      name: p.name,
      description: p.remark || '',
      planStatus: p.status || 'DRAFT',
      version: p.version || 1,
      updateTime: p.modifyDate ? new Date(p.modifyDate).getTime() : Date.now(),
      cells: model.cells,
      groups: model.groups
    };
  }

  var InstanceApi = {
    list: function () {
      if (!useRemote()) return Promise.resolve({ ok: true, body: Store.listInstances(), local: true });
      return requestAll('/plan/list', { method: 'GET' }).then(function (res) {
        if (!res.ok) return { ok: true, body: Store.listInstances(), local: true, msg: res.msg };
        var list = (res.body || []).map(planToInstance);
        return { ok: true, body: list };
      }).catch(function () {
        return { ok: true, body: Store.listInstances(), local: true };
      });
    },
    findById: function (id) {
      if (!useRemote()) return Promise.resolve({ ok: true, body: Store.getInstance(id), local: true });
      return request('/plan/findById?id=' + encodeURIComponent(id), { method: 'GET' }).then(function (res) {
        if (!res.ok || !res.body) return { ok: true, body: Store.getInstance(id), local: true };
        return { ok: true, body: planToInstance(res.body) };
      }).catch(function () {
        return { ok: true, body: Store.getInstance(id), local: true };
      });
    },
    save: function (inst) {
      Store.saveInstance(inst);
      if (!useRemote()) return Promise.resolve({ ok: true, body: inst, local: true });
      var plan = {
        id: inst.id,
        name: inst.name,
        remark: inst.description,
        status: inst.planStatus || 'DRAFT',
        dsl: JSON.stringify(Store.toDSL(inst))
      };
      return request('/plan/save', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(plan)
      });
    },
    publish: function (id) {
      if (!useRemote()) {
        var inst = Store.getInstance(id);
        if (inst) { inst.planStatus = 'PUBLISHED'; Store.saveInstance(inst); }
        return Promise.resolve({ ok: true, body: inst, local: true });
      }
      return request('/plan/publish?id=' + encodeURIComponent(id), { method: 'POST' }).then(function (res) {
        if (res.ok && res.body) {
          var mapped = planToInstance(res.body);
          Store.saveInstance(Object.assign(Store.getInstance(id) || {}, mapped));
        }
        return res;
      });
    },
    remove: function (ids) {
      (ids || []).forEach(function (id) { Store.removeInstance(id); });
      if (!useRemote()) return Promise.resolve({ ok: true, body: 'success', local: true });
      return request('/plan/delete', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(ids)
      });
    }
  };

  /* ==================== 算子 ==================== */
  var OperatorApi = {
    list: function (type) {
      if (!REMOTE.operator) return Promise.resolve({ ok: true, body: Store.listOperators(type), local: true });
      return request('/operator/list' + (type ? '?opType=' + encodeURIComponent(type) : ''), { method: 'GET' });
    },
    findById: function (id) {
      if (!REMOTE.operator) return Promise.resolve({ ok: true, body: Store.getOperator(id), local: true });
      return request('/operator/findById?id=' + encodeURIComponent(id), { method: 'GET' });
    },
    save: function (op) {
      if (!REMOTE.operator) return Promise.resolve({ ok: true, body: Store.saveOperator(op), local: true });
      return request('/operator/save', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(op)
      });
    },
    remove: function (ids) {
      if (!REMOTE.operator) {
        Store.removeOperators(ids);
        return Promise.resolve({ ok: true, body: 'success', local: true });
      }
      return request('/operator/delete', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(ids)
      });
    },
    /**
     * 注册为复用算子（跨实例可见）。
     * 后端契约建议：POST /operator/register  body: [opId]
     */
    register: function (ids) {
      ids = Array.isArray(ids) ? ids : [ids];
      if (!REMOTE.operator) {
        var fail = null;
        ids.forEach(function (id) {
          var r = Store.registerOperator(id);
          if (!r.ok && !fail) fail = r.msg;
        });
        if (fail) return Promise.resolve({ ok: false, msg: fail, local: true });
        return Promise.resolve({ ok: true, body: 'success', local: true });
      }
      return request('/operator/register', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(ids)
      });
    }
  };

  /* ==================== 环境配置 ====================
   * shell 执行环境 / sql 数据库连接的 CRUD 与连通性测试。
   * 后端契约建议：
   *   GET  /env/list?kind=shell|sql
   *   POST /env/save
   *   POST /env/delete            body: [envId]
   *   POST /env/test              body: { envId }  → { ok, msg, latency }
   * 本地兜底：CRUD 走 Store；test 按协议做尽可能真实的探测（见 testEnv）。
   */
  var REMOTE_ENV = false;

  /**
   * 本地连通性探测。
   * 浏览器无法直接建 TCP/SSH/数据库连接，因此按协议做能力范围内的探测：
   *   - shell：对 host:port 发起 fetch，能连上（即使跨域报错）说明端口开放；
   *   - sql  ：同法探测数据库端口。
   * 明确标注为「端口可达性」而非「登录鉴权」，避免给出误导性结论。
   * 后端 /env/test 就绪后由 REMOTE_ENV 开关接管，做真正的握手与鉴权。
   */
  function probePort(env) {
    var started = Date.now();
    var host = env.host;
    var defPort = { mysql: 3306, postgresql: 5432, oracle: 1521, sqlserver: 1433, dameng: 5236 };
    var port = env.port || (env.kind === 'shell' ? 22 : (defPort[env.dbType] || 3306));
    if (!host) return Promise.resolve({ ok: false, msg: '未配置主机地址', latency: 0 });

    var url = (env.kind === 'shell' ? 'http' : 'http') + '://' + host + ':' + port + '/';
    var ctrl = (typeof AbortController !== 'undefined') ? new AbortController() : null;
    var timer = setTimeout(function () { if (ctrl) ctrl.abort(); }, 5000);

    return fetch(url, { method: 'GET', mode: 'no-cors', signal: ctrl ? ctrl.signal : undefined })
      .then(function () {
        clearTimeout(timer);
        return { ok: true, msg: '端口 ' + host + ':' + port + ' 可达', latency: Date.now() - started };
      }, function (err) {
        clearTimeout(timer);
        /* no-cors 下跨域响应会被拦截成 opaque，但连接成功不会进这里；
           走到这里通常是 ECONNREFUSED / DNS 失败 / 超时。 */
        var msg = (err && err.name === 'AbortError')
          ? '连接超时（5s），请检查主机地址与网络'
          : '无法连接 ' + host + ':' + port;
        return { ok: false, msg: msg, latency: Date.now() - started };
      });
  }

  var EnvApi = {
    list: function (kind) {
      if (!REMOTE_ENV) return Promise.resolve({ ok: true, body: Store.listEnvs(kind), local: true });
      return request('/env/list' + (kind ? '?kind=' + encodeURIComponent(kind) : ''), { method: 'GET' });
    },
    save: function (env) {
      if (!REMOTE_ENV) return Promise.resolve({ ok: true, body: Store.saveEnv(env), local: true });
      return request('/env/save', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(env)
      });
    },
    remove: function (id) {
      if (!REMOTE_ENV) return Promise.resolve({ ok: true, body: Store.removeEnv(id), local: true });
      return request('/env/delete', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify([id])
      });
    },
    /** 连通性测试：返回 { ok, msg, latency }，并回写 lastTest 便于回看 */
    test: function (env) {
      var run = REMOTE_ENV
        ? request('/env/test', {
          method: 'POST', headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ envId: env.id })
        }, 20000)
        : probePort(env);

      return run.then(function (res) {
        var r = (res && res.body !== undefined) ? res.body : res;
        var out = {
          ok: !!(r && (r.ok === true || r.success === true)),
          msg: (r && (r.msg || r.message)) || (r && r.ok ? '连接成功' : '连接失败'),
          latency: (r && r.latency) || 0
        };
        if (!out.ok && out.msg === '连接失败' && res && res.status) {
          out.msg = '测试接口返回 ' + res.status;
        }
        if (env && env.id) Store.markEnvTest(env.id, out);
        return out;
      }, function () {
        var out = { ok: false, msg: '测试请求失败，请确认后端服务可用', latency: 0 };
        if (env && env.id) Store.markEnvTest(env.id, out);
        return out;
      });
    }
  };

  /* ==================== 运行记录 ==================== */
  var RunApi = {
    list: function (instId) {
      if (!useRemote()) return Promise.resolve({ ok: true, body: Store.listRuns(instId), local: true });
      return requestAll('/inst/list?planId=' + encodeURIComponent(instId), { method: 'GET' }).then(function (res) {
        if (!res.ok) return { ok: true, body: Store.listRuns(instId), local: true };
        return { ok: true, body: res.body || [] };
      }).catch(function () {
        return { ok: true, body: Store.listRuns(instId), local: true };
      });
    },
    findById: function (instId, runId) {
      if (!useRemote()) return Promise.resolve({ ok: true, body: Store.getRun(instId, runId), local: true });
      return request('/inst/detail?id=' + encodeURIComponent(runId), { method: 'GET' });
    },
    remove: function (instId, runId) {
      if (!useRemote()) { Store.removeRun(instId, runId); return Promise.resolve({ ok: true, local: true }); }
      /* 后端删除实例时级联清理任务、日志与实例目录下的本地文件 */
      return request('/inst/delete', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify([runId])
      });
    }
  };

  var LogApi = {
    listByRun: function (runId) {
      if (!useRemote()) return Promise.resolve({ ok: true, body: [], local: true });
      return requestAll('/instlog/list?instId=' + encodeURIComponent(runId), { method: 'GET' }, 200);
    },
    listByNode: function (runId, nodeId) {
      if (!useRemote()) return Promise.resolve({ ok: true, body: [], local: true });
      return requestAll('/instlog/list?instId=' + encodeURIComponent(runId) + '&nodeId=' + encodeURIComponent(nodeId), { method: 'GET' }, 200);
    }
  };

  /* ==================== 运行实例（后端已实现） ==================== */
  /**
   * POST /inst/run/or/getResult/{planId}  (multipart/form-data)
   * 后端保留字段带 `servea_` 前缀；请求头由后端自动采集。
   */
  function runOrGetResult(planId, form) {
    var fd = new FormData();
    fd.append('servea_optType', form.optType || 'run');
    fd.append('servea_sync', (form.sync === true || form.sync === 'true') ? 'true' : 'false');
    if (form.instName) fd.append('servea_instName', form.instName);
    if (form.instId) fd.append('servea_instId', form.instId);
    if (form.idempotencyKey) fd.append('servea_idempotencyKey', form.idempotencyKey);
    /* 文件入参：schema 中 type=file 的字段，以文件域原样提交 */
    var files = form.files || {};
    Object.keys(files).forEach(function (k) {
      var f = files[k];
      if (!f) return;
      fd.append(k, f, f.name || k);
    });
    var params = form.params || {};
    Object.keys(params).forEach(function (k) {
      var v = params[k];
      if (v === null || v === undefined) return;
      fd.append(k, typeof v === 'object' ? JSON.stringify(v) : String(v));
    });
    var headers = {};
    if (form.traceId) headers['X-Trace-Id'] = form.traceId;
    if (form.idempotencyKey) headers['X-Idempotency-Key'] = form.idempotencyKey;
    return request('/inst/run/or/getResult/' + encodeURIComponent(planId), { method: 'POST', headers: headers, body: fd }, 60000);
  }

  /* ==================== 算子注册（后端已实现的旧接口） ==================== */
  function saveRegisterInfo(entity) {
    return request('/registerOperator/save', {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(entity)
    });
  }
  function deleteRegisterInfo(ids) {
    return request('/registerOperator/delete', {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(ids || [])
    });
  }
  function findRegisterInfo(id) {
    return request('/registerOperator/findById?id=' + encodeURIComponent(id), { method: 'GET' });
  }

  /**
   * 连通性检测：后端无健康检查端点，
   * findById 在 id 不存在时返回 200 null，适合做探针。
   */
  function ping() {
    function fallback() {
      return request('/registerOperator/findById?id=__ping__', { method: 'GET' }, 5000).then(function (res) {
        if (res && res.ok) return res;
        throw new Error('HTTP ' + (res ? res.status : '未知'));
      });
    }
    return request('/health', { method: 'GET' }, 5000).then(function (res) {
      if (res && res.ok) return res;
      return fallback();
    }, fallback);
  }

  global.Api = {
    base: base,
    url: url,
    REMOTE: REMOTE,

    // 本地/远程统一入口
    instance: InstanceApi,
    operator: OperatorApi,
    env: EnvApi,
    run: RunApi,
    log: LogApi,

    // 后端已实现
    runOrGetResult: runOrGetResult,
    saveRegisterInfo: saveRegisterInfo,
    deleteRegisterInfo: deleteRegisterInfo,
    findRegisterInfo: findRegisterInfo,
    ping: ping
  };
})(window);
