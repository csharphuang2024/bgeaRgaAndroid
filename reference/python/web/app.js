const $ = (id) => document.getElementById(id);
let token = '';

function status(id, message, error = false) {
  const element = $(id);
  element.textContent = message;
  element.classList.toggle('error', error);
}

async function request(path, data) {
  const options = data === undefined ? {} : {
    method: 'POST',
    headers: {'Content-Type': 'application/json', 'X-App-Token': token},
    body: JSON.stringify(data),
  };
  const response = await fetch(path, options);
  const result = await response.json();
  if (!response.ok) throw new Error(result.error || `请求失败 (${response.status})`);
  return result;
}

async function loadDocuments() {
  try {
    const {documents} = await request('/api/documents');
    $('document-count').textContent = `共 ${documents.length} 个文档`;
    $('documents').replaceChildren();
    if (!documents.length) {
      const empty = document.createElement('div');
      empty.className = 'empty';
      empty.textContent = '还没有文档，请先导入。';
      $('documents').append(empty);
    }
    for (const item of documents) {
      const node = document.createElement('div');
      node.className = 'document';
      const title = document.createElement('div');
      title.textContent = item.source;
      const count = document.createElement('small');
      count.textContent = `${item.chunks} 个文本块`;
      node.append(title, count);
      $('documents').append(node);
    }
  } catch (error) {
    $('document-count').textContent = `加载失败：${error.message}`;
  }
}

async function loadModels() {
  const previous = $('model').value;
  try {
    const {models} = await request('/api/models');
    $('model').replaceChildren(new Option('仅检索资料', ''));
    for (const model of models) $('model').add(new Option(`Ollama · ${model}`, model));
    $('model').value = models.includes(previous) ? previous : (models[0] || '');
    status('model-status', models.length ? '回答将发送至配置的 Ollama 服务。' : '未发现 Ollama 模型，可先使用仅检索模式。');
  } catch (error) {
    status('model-status', `无法加载 Ollama 模型：${error.message}。仍可选择仅检索资料。`, true);
  }
}

function message(label, text, type) {
  const wrapper = document.createElement('div');
  wrapper.className = `message ${type}`;
  const heading = document.createElement('div');
  heading.className = 'message-label';
  heading.textContent = label;
  const body = document.createElement('div');
  body.className = 'bubble';
  body.textContent = text;
  wrapper.append(heading, body);
  $('conversation').append(wrapper);
  return wrapper;
}

$('files').addEventListener('change', async (event) => {
  const files = Array.from(event.target.files);
  if (!files.length) return;
  event.target.disabled = true;
  const messages = [];
  for (const file of files) {
    status('upload-status', `正在导入 ${file.name}…`);
    try {
      if (file.size > 1400000) throw new Error('文件过大，单文件最多约 1.4 MB');
      const text = new TextDecoder('utf-8', {fatal: true}).decode(await file.arrayBuffer());
      const result = await request('/api/ingest', {name: file.name, text});
      messages.push(`✓ ${result.name}：${result.chunks} 个文本块`);
    } catch (error) {
      messages.push(`× ${file.name}：${error.message}`);
    }
  }
  status('upload-status', messages.join('\n'), messages.some((item) => item.startsWith('×')));
  event.target.value = '';
  event.target.disabled = false;
  await loadDocuments();
});

$('ask-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  const question = $('question').value.trim();
  if (!question) return;
  $('ask-button').disabled = true;
  status('ask-status', '正在检索并生成回答，请稍候…');
  const welcome = document.querySelector('.welcome');
  if (welcome) welcome.remove();
  message('你', question, 'user');
  try {
    const result = await request('/api/ask', {question, model: $('model').value});
    let answer = result.answer || (result.results.length ? '以下是检索到的资料（未调用生成模型）。' : '没有找到资料，请先导入文档。');
    const wrapper = message('知识库', answer, 'assistant');
    for (const [index, item] of result.results.entries()) {
      const details = document.createElement('details');
      details.className = 'source';
      const summary = document.createElement('summary');
      summary.textContent = `[${index + 1}] ${item.source} · 块 ${item.chunk_index} · 距离 ${item.distance.toFixed(4)}`;
      const content = document.createElement('p');
      content.textContent = item.text;
      details.append(summary, content);
      wrapper.append(details);
    }
    $('question').value = '';
    status('ask-status', '');
  } catch (error) {
    status('ask-status', `回答失败：${error.message}`, true);
  } finally {
    $('ask-button').disabled = false;
  }
});

$('refresh').addEventListener('click', loadDocuments);
$('reload-models').addEventListener('click', loadModels);
$('example').addEventListener('click', () => { $('question').value = '年假怎么申请？'; $('question').focus(); });

(async () => {
  try {
    const config = await request('/api/config');
    token = config.token;
    $('database').textContent = `数据库：${config.database}`;
    await Promise.all([loadDocuments(), loadModels()]);
  } catch (error) {
    status('ask-status', `初始化失败：${error.message}，请刷新页面重试。`, true);
  }
})();
