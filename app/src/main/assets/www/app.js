(function () {
  const native = window.SaraNative;

  const state = {
    profiles: [],
    conversations: [],
    activeConversationId: null,
    messages: [],
    attachments: [],
    preferences: {
      themeMode: 'system',
      autoScroll: true,
      streaming: true,
      fontScale: 'normal',
    },
    systemDark: window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches,
    editingProfileId: null,
    keyVisible: false,
    clearKeyPending: false,
    freeOnlyFilter: false,
    fetchedModels: [],
    streamingRequestId: null,
    streamingMessageId: null,
    streamingRaf: null,
    streamDirty: false,
    pendingTruncateTimestamp: -1,
    userScrolledUp: false,
    drawerOpen: false,
    settingsOpen: false,
    attachMenuOpen: false,
    modalHandler: null,
    toastTimer: null,
    searchTimer: null,
  };

  const els = {};
  function cacheElements() {
    [
      'btn-menu', 'btn-model-pill', 'model-status-dot', 'model-pill-label', 'btn-new-chat',
      'chat-scroll', 'empty-state', 'setup-banner-btn', 'setup-banner-text', 'starter-chips',
      'messages-list', 'btn-scroll-bottom', 'attach-strip', 'attach-menu', 'btn-attach',
      'btn-pick-image', 'btn-pick-doc', 'composer-input', 'btn-send', 'scrim',
      'history-drawer', 'btn-drawer-new', 'history-search', 'btn-clear-search', 'history-list',
      'btn-drawer-settings', 'btn-quick-theme', 'settings-sheet', 'btn-close-settings',
      'provider-tabs', 'provider-hint', 'custom-label-group', 'input-label',
      'input-base-url', 'opencode-alt-row', 'btn-opencode-alt',
      'input-api-key', 'saved-key-badge', 'btn-toggle-key', 'btn-clear-key',
      'input-model', 'btn-fetch-models', 'fetch-models-label', 'model-picker-wrap',
      'model-filter-input', 'btn-filter-free', 'model-list', 'models-error',
      'btn-save-profile', 'theme-segmented', 'font-segmented',
      'input-system-prompt', 'input-temp', 'temp-value', 'toggle-streaming',
      'toggle-autoscroll', 'btn-clear-history',
      'modal-dialog', 'modal-title', 'modal-message', 'modal-input',
      'btn-modal-cancel', 'btn-modal-confirm', 'toast',
    ].forEach((id) => {
      els[id] = document.getElementById(id);
    });
  }

  function getActiveProfile() {
    return state.profiles.find((p) => p.isActive) || state.profiles[0] || null;
  }

  function getEditingProfile() {
    return state.profiles.find((p) => p.id === state.editingProfileId) || getActiveProfile();
  }

  function isProfileReady(profile) {
    if (!profile) return false;
    if (!profile.baseUrl || !profile.modelId) return false;
    if (profile.providerType !== 'custom' && !profile.hasKey) return false;
    return true;
  }

  function notifyModalState() {
    const anyOpen = state.drawerOpen || state.settingsOpen || !els['modal-dialog'].classList.contains('hidden') || state.attachMenuOpen;
    if (native && native.setModalOpen) {
      native.setModalOpen(anyOpen);
    }
  }

  function applyTheme() {
    const mode = state.preferences.themeMode || 'system';
    const resolved = mode === 'system' ? (state.systemDark ? 'dark' : 'light') : mode;
    document.documentElement.setAttribute('data-theme', resolved);
    document.documentElement.setAttribute('data-font', state.preferences.fontScale || 'normal');

    const iconKey = mode === 'dark' ? 'moon' : mode === 'light' ? 'sun' : 'monitor';
    els['btn-quick-theme'].innerHTML = window.SaraIcons[iconKey];

    els['theme-segmented'].querySelectorAll('[data-theme-choice]').forEach((btn) => {
      btn.classList.toggle('active', btn.getAttribute('data-theme-choice') === mode);
    });
    els['font-segmented'].querySelectorAll('[data-font-choice]').forEach((btn) => {
      btn.classList.toggle('active', btn.getAttribute('data-font-choice') === (state.preferences.fontScale || 'normal'));
    });

    els['toggle-streaming'].checked = !!state.preferences.streaming;
    els['toggle-autoscroll'].checked = !!state.preferences.autoScroll;
  }

  function showToast(message, kind = 'info') {
    if (!message) return;
    els.toast.textContent = message;
    els.toast.classList.remove('hidden', 'error');
    if (kind === 'error') els.toast.classList.add('error');
    clearTimeout(state.toastTimer);
    state.toastTimer = setTimeout(() => {
      els.toast.classList.add('hidden');
    }, 2400);
  }

  function haptic(style = 'light') {
    if (native && native.haptic) native.haptic(style);
  }

  function updateHeader() {
    const profile = getActiveProfile();
    const ready = isProfileReady(profile);
    els['model-status-dot'].classList.toggle('ready', ready);

    if (profile && profile.modelId) {
      const shortModel = profile.modelId.includes('/')
        ? profile.modelId.split('/').pop()
        : profile.modelId;
      els['model-pill-label'].textContent = shortModel.replace(/:free$/, ' · free');
    } else if (profile) {
      els['model-pill-label'].textContent = profile.label;
    } else {
      els['model-pill-label'].textContent = 'Sara';
    }

    if (!ready) {
      els['setup-banner-btn'].classList.remove('hidden');
      els['setup-banner-text'].textContent = profile && !profile.hasKey && profile.providerType !== 'custom'
        ? `Add ${profile.label} API key to start`
        : 'Connect OpenCode, OpenRouter, or Groq';
    } else {
      els['setup-banner-btn'].classList.add('hidden');
    }
  }

  function updateComposerState() {
    const isStreaming = !!state.streamingRequestId;
    const hasContent = els['composer-input'].value.trim().length > 0 || state.attachments.length > 0;
    const sendBtn = els['btn-send'];

    if (isStreaming) {
      sendBtn.innerHTML = window.SaraIcons.stop;
      sendBtn.classList.remove('disabled');
      sendBtn.classList.add('streaming');
      sendBtn.setAttribute('aria-label', 'Stop generating');
    } else {
      sendBtn.innerHTML = window.SaraIcons.arrowUp;
      sendBtn.classList.remove('streaming');
      sendBtn.classList.toggle('disabled', !hasContent);
      sendBtn.setAttribute('aria-label', 'Send message');
    }
  }

  function autoResizeComposer() {
    const ta = els['composer-input'];
    ta.style.height = 'auto';
    ta.style.height = `${Math.min(132, Math.max(38, ta.scrollHeight))}px`;
  }

  function renderAttachments() {
    const strip = els['attach-strip'];
    if (!state.attachments.length) {
      strip.classList.add('hidden');
      strip.innerHTML = '';
      updateComposerState();
      return;
    }
    strip.classList.remove('hidden');
    strip.innerHTML = state.attachments.map((att, idx) => {
      const preview = att.kind === 'image' && att.dataUrl
        ? `<img class="attach-thumb" src="${att.dataUrl}" alt="${window.SaraMarkdown.escapeHtml(att.name)}" />`
        : `<span class="mini-icon muted-icon">${window.SaraIcons.paperclip}</span>`;
      return `
        <div class="attach-chip glass-surface">
          ${preview}
          <span class="attach-chip-name">${window.SaraMarkdown.escapeHtml(att.name)}</span>
          <button class="attach-remove" type="button" data-remove-att="${idx}" aria-label="Remove attachment">
            ${window.SaraIcons.x}
          </button>
        </div>
      `;
    }).join('');
    updateComposerState();
  }

  function buildMessageHtml(msg, index) {
    if (msg.role === 'user') {
      const atts = Array.isArray(msg.attachments) ? msg.attachments : [];
      const attHtml = atts.length
        ? `<div class="msg-attachments">${atts.map((a) => {
            if (a.kind === 'image' && a.dataUrl) {
              return `<img class="msg-att-img" src="${a.dataUrl}" alt="${window.SaraMarkdown.escapeHtml(a.name || 'Photo')}" />`;
            }
            return `<span class="msg-att-file"><span class="tiny-svg">${window.SaraIcons.paperclip}</span>${window.SaraMarkdown.escapeHtml(a.name || 'File')}</span>`;
          }).join('')}</div>`
        : '';
      return `
        <div class="msg-row user" data-msg-id="${msg.id}">
          ${attHtml}
          ${msg.content ? `<div class="user-bubble">${window.SaraMarkdown.escapeHtml(msg.content)}</div>` : ''}
          <div class="msg-actions">
            <button class="msg-action-btn" type="button" data-action="copy" data-msg-index="${index}" aria-label="Copy message">${window.SaraIcons.copy}</button>
            <button class="msg-action-btn" type="button" data-action="edit" data-msg-index="${index}" aria-label="Edit and resend">${window.SaraIcons.pencil}</button>
          </div>
        </div>
      `;
    }

    if (msg.status === 'error') {
      return `
        <div class="msg-row assistant" data-msg-id="${msg.id}">
          <div class="error-card">
            <div class="error-top">
              <span class="mini-icon">${window.SaraIcons.alert}</span>
              <span>${window.SaraMarkdown.escapeHtml(msg.errorMessage || 'Could not reach the provider.')}</span>
            </div>
            <div class="error-actions">
              <button class="err-btn" type="button" data-action="retry" data-msg-index="${index}">Retry</button>
              <button class="err-btn" type="button" data-action="open-settings">API Settings</button>
            </div>
          </div>
        </div>
      `;
    }

    const isStreamingThis = state.streamingMessageId === msg.id;
    const extracted = window.SaraMarkdown.extractThinking(msg.content);
    const combinedThinking = [msg.reasoning || '', extracted.thinking || ''].filter(Boolean).join('\n\n').trim();

    let thinkHtml = '';
    if (combinedThinking) {
      const openAttr = isStreamingThis && extracted.thinkingOpen ? 'open' : '';
      thinkHtml = `
        <details class="thinking-box" ${openAttr}>
          <summary>
            <span class="tiny-svg">${window.SaraIcons.brain}</span>
            <span>${isStreamingThis && !extracted.content ? 'Thinking...' : 'Thought process'}</span>
          </summary>
          <div class="thinking-content">${window.SaraMarkdown.escapeHtml(combinedThinking)}</div>
        </details>
      `;
    }

    const bodyHtml = extracted.content
      ? window.SaraMarkdown.render(extracted.content)
      : (isStreamingThis ? `<div class="thinking-indicator"><span class="pulse-orb"></span><span>Thinking...</span></div>` : '');

    const stoppedHtml = msg.status === 'stopped' ? `<span class="stopped-tag">Stopped</span>` : '';
    const showActions = !isStreamingThis && (extracted.content || msg.content);
    const actionsHtml = showActions
      ? `<div class="msg-actions">
          <button class="msg-action-btn" type="button" data-action="copy" data-msg-index="${index}" aria-label="Copy reply">${window.SaraIcons.copy}</button>
          <button class="msg-action-btn" type="button" data-action="regenerate" data-msg-index="${index}" aria-label="Regenerate reply">${window.SaraIcons.refresh}</button>
        </div>`
      : '';

    return `
      <div class="msg-row assistant" data-msg-id="${msg.id}">
        <div class="assistant-block">
          ${thinkHtml}
          <div class="assistant-body">${bodyHtml}</div>
          ${stoppedHtml}
          ${actionsHtml}
        </div>
      </div>
    `;
  }

  function renderMessages() {
    if (!state.messages.length) {
      els['empty-state'].classList.remove('hidden');
      els['messages-list'].classList.add('hidden');
      els['messages-list'].innerHTML = '';
      els['btn-scroll-bottom'].classList.add('hidden');
      return;
    }
    els['empty-state'].classList.add('hidden');
    els['messages-list'].classList.remove('hidden');
    els['messages-list'].innerHTML = state.messages.map((m, idx) => buildMessageHtml(m, idx)).join('');
  }

  function updateStreamingBubbleOnly() {
    if (!state.streamingMessageId) return;
    const idx = state.messages.findIndex((m) => m.id === state.streamingMessageId);
    if (idx === -1) return;
    const existing = els['messages-list'].querySelector(`[data-msg-id="${state.streamingMessageId}"]`);
    if (existing) {
      const temp = document.createElement('div');
      temp.innerHTML = buildMessageHtml(state.messages[idx], idx).trim();
      existing.replaceWith(temp.firstChild);
    } else {
      renderMessages();
    }
    if (state.preferences.autoScroll && !state.userScrolledUp) {
      scrollToBottom(false);
    }
  }

  function scheduleStreamRender() {
    if (state.streamDirty) return;
    state.streamDirty = true;
    state.streamingRaf = requestAnimationFrame(() => {
      state.streamDirty = false;
      updateStreamingBubbleOnly();
    });
  }

  function scrollToBottom(smooth = true) {
    const scroller = els['chat-scroll'];
    if (smooth) {
      scroller.scrollTo({ top: scroller.scrollHeight, behavior: 'smooth' });
    } else {
      scroller.scrollTop = scroller.scrollHeight;
    }
  }

  function startNewChat() {
    if (state.streamingRequestId && native && native.cancelStream) {
      native.cancelStream(state.streamingRequestId);
    }
    state.streamingRequestId = null;
    state.streamingMessageId = null;
    state.activeConversationId = null;
    state.messages = [];
    state.attachments = [];
    state.pendingTruncateTimestamp = -1;
    state.userScrolledUp = false;
    els['composer-input'].value = '';
    autoResizeComposer();
    renderAttachments();
    renderMessages();
    updateComposerState();
    renderHistory();
    closeAllOverlays();
    haptic('light');
  }

  function triggerSend(overrideText, opts = {}) {
    if (state.streamingRequestId && !opts.force) {
      native && native.cancelStream(state.streamingRequestId);
      haptic('light');
      return;
    }

    const profile = getActiveProfile();
    if (!isProfileReady(profile)) {
      openSettingsSheet(profile ? profile.id : null);
      showToast('Configure your API provider first', 'error');
      return;
    }

    const text = overrideText !== undefined ? String(overrideText).trim() : els['composer-input'].value.trim();
    const attachments = opts.attachments || state.attachments.slice();
    if (!opts.regenerate && !text && !attachments.length) return;

    const requestId = `req_${Date.now()}_${Math.random().toString(36).slice(2, 7)}`;
    state.streamingRequestId = requestId;
    state.userScrolledUp = false;

    if (!opts.regenerate && overrideText === undefined) {
      els['composer-input'].value = '';
      autoResizeComposer();
      state.attachments = [];
      renderAttachments();
    }

    updateComposerState();
    haptic('medium');

    const truncateTs = opts.truncateFromTimestamp !== undefined
      ? opts.truncateFromTimestamp
      : state.pendingTruncateTimestamp;
    state.pendingTruncateTimestamp = -1;

    const payload = {
      conversationId: state.activeConversationId || '',
      profileId: profile.id,
      text,
      attachments,
      regenerate: !!opts.regenerate,
      truncateFromTimestamp: truncateTs || -1,
    };

    native && native.sendMessage(requestId, JSON.stringify(payload));
  }

  function groupConversations(items) {
    const now = new Date();
    const todayStart = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
    const yesterdayStart = todayStart - 86400000;
    const pinned = [];
    const today = [];
    const yesterday = [];
    const earlier = [];

    items.forEach((c) => {
      if (c.pinned) pinned.push(c);
      else if (c.updatedAt >= todayStart) today.push(c);
      else if (c.updatedAt >= yesterdayStart) yesterday.push(c);
      else earlier.push(c);
    });

    return [
      { label: 'Pinned', items: pinned },
      { label: 'Today', items: today },
      { label: 'Yesterday', items: yesterday },
      { label: 'Earlier', items: earlier },
    ].filter((g) => g.items.length > 0);
  }

  function renderHistory() {
    const list = els['history-list'];
    if (!state.conversations.length) {
      const q = els['history-search'].value.trim();
      list.innerHTML = `<div class="history-empty">${q ? 'No matching chats' : 'No saved chats yet'}</div>`;
      return;
    }

    const groups = groupConversations(state.conversations);
    list.innerHTML = groups.map((g) => `
      <div class="history-group-label">${g.label}</div>
      ${g.items.map((c) => `
        <div class="history-item ${c.id === state.activeConversationId ? 'active' : ''}" data-conv-id="${c.id}">
          <div class="history-item-title">
            ${c.pinned ? `<span class="mini-icon">${window.SaraIcons.pin}</span>` : ''}
            <span>${window.SaraMarkdown.escapeHtml(c.title)}</span>
          </div>
          <button class="history-more-btn" type="button" data-conv-menu="${c.id}" aria-label="Chat options">${window.SaraIcons.more}</button>
        </div>
      `).join('')}
    `).join('');
  }

  /* Overlay Management */
  function openDrawer() {
    closeSettingsSheet(false);
    closeAttachMenu();
    state.drawerOpen = true;
    els['history-drawer'].classList.add('open');
    els['history-drawer'].setAttribute('aria-hidden', 'false');
    els.scrim.classList.remove('hidden');
    notifyModalState();
    haptic('light');
  }

  function closeDrawer(updateScrim = true) {
    state.drawerOpen = false;
    els['history-drawer'].classList.remove('open');
    els['history-drawer'].setAttribute('aria-hidden', 'true');
    if (updateScrim && !state.settingsOpen && els['modal-dialog'].classList.contains('hidden')) {
      els.scrim.classList.add('hidden');
    }
    notifyModalState();
  }

  function openSettingsSheet(profileId) {
    closeDrawer(false);
    closeAttachMenu();
    const target = (profileId && state.profiles.find((p) => p.id === profileId)) || getActiveProfile();
    state.editingProfileId = target ? target.id : null;
    state.clearKeyPending = false;
    state.keyVisible = false;
    renderSettingsSheet();
    state.settingsOpen = true;
    els['settings-sheet'].classList.add('open');
    els['settings-sheet'].setAttribute('aria-hidden', 'false');
    els.scrim.classList.remove('hidden');
    notifyModalState();
    haptic('light');
  }

  function closeSettingsSheet(updateScrim = true) {
    state.settingsOpen = false;
    els['settings-sheet'].classList.remove('open');
    els['settings-sheet'].setAttribute('aria-hidden', 'true');
    els['input-api-key'].blur();
    if (updateScrim && !state.drawerOpen && els['modal-dialog'].classList.contains('hidden')) {
      els.scrim.classList.add('hidden');
    }
    notifyModalState();
  }

  function closeAttachMenu() {
    state.attachMenuOpen = false;
    els['attach-menu'].classList.add('hidden');
    notifyModalState();
  }

  function closeModal() {
    els['modal-dialog'].classList.add('hidden');
    state.modalHandler = null;
    if (!state.drawerOpen && !state.settingsOpen) {
      els.scrim.classList.add('hidden');
    }
    notifyModalState();
  }

  function closeAllOverlays() {
    closeDrawer(false);
    closeSettingsSheet(false);
    closeAttachMenu();
    closeModal();
    els.scrim.classList.add('hidden');
    notifyModalState();
  }

  function openModal({ title, message = '', inputValue = null, confirmText = 'Save', danger = false, onConfirm }) {
    els['modal-title'].textContent = title;
    if (message) {
      els['modal-message'].textContent = message;
      els['modal-message'].classList.remove('hidden');
    } else {
      els['modal-message'].classList.add('hidden');
    }
    if (inputValue !== null) {
      els['modal-input'].value = inputValue;
      els['modal-input'].classList.remove('hidden');
      setTimeout(() => els['modal-input'].focus(), 60);
    } else {
      els['modal-input'].classList.add('hidden');
    }
    els['btn-modal-confirm'].textContent = confirmText;
    els['btn-modal-confirm'].classList.toggle('danger', danger);
    els['btn-modal-confirm'].classList.toggle('primary', !danger);
    state.modalHandler = onConfirm;
    els['modal-dialog'].classList.remove('hidden');
    els.scrim.classList.remove('hidden');
    notifyModalState();
  }

  /* Settings Sheet Rendering */
  function getProviderHint(type) {
    switch (type) {
      case 'opencode':
        return 'OpenCode Inference (OpenAI-compatible). Some free-tier models restrict external apps; use a personal Console key or OpenRouter/Groq if you hit 403.';
      case 'openrouter':
        return 'OpenRouter offers many free models ending in :free. Tap Fetch models to browse and filter them.';
      case 'groq':
        return 'Groq provides ultra-fast free-tier inference for open models like llama-3.3-70b-versatile.';
      default:
        return 'Any HTTPS OpenAI-compatible server exposing /chat/completions (and optionally /models).';
    }
  }

  function renderSettingsSheet() {
    const profile = getEditingProfile();
    els['provider-tabs'].innerHTML = state.profiles.map((p) => `
      <button class="seg-btn ${profile && p.id === profile.id ? 'active' : ''}" type="button" data-provider-id="${p.id}">
        ${window.SaraMarkdown.escapeHtml(p.label)}
      </button>
    `).join('');

    if (!profile) return;

    els['provider-hint'].textContent = getProviderHint(profile.providerType);
    els['custom-label-group'].classList.toggle('hidden', profile.providerType !== 'custom');
    els['opencode-alt-row'].classList.toggle('hidden', profile.providerType !== 'opencode');
    els['input-label'].value = profile.label || '';
    els['input-base-url'].value = profile.baseUrl || '';
    els['input-api-key'].value = '';
    els['input-api-key'].type = state.keyVisible ? 'text' : 'password';
    els['btn-toggle-key'].innerHTML = state.keyVisible ? window.SaraIcons.eyeOff : window.SaraIcons.eye;

    if (profile.hasKey && !state.clearKeyPending) {
      els['saved-key-badge'].textContent = `Saved ${profile.maskedKey}`;
      els['saved-key-badge'].classList.remove('hidden');
      els['btn-clear-key'].classList.remove('hidden');
      els['input-api-key'].placeholder = 'Enter new key to replace';
    } else {
      els['saved-key-badge'].classList.add('hidden');
      els['btn-clear-key'].classList.add('hidden');
      els['input-api-key'].placeholder = profile.providerType === 'custom'
        ? 'Optional API key (encrypted locally)'
        : 'Paste API key (stored encrypted)';
    }

    els['input-model'].value = profile.modelId || '';
    els['input-system-prompt'].value = profile.systemPrompt || '';
    els['input-temp'].value = String(profile.temperature ?? 0.7);
    els['temp-value'].textContent = Number(profile.temperature ?? 0.7).toFixed(1);
    els['models-error'].classList.add('hidden');

    state.fetchedModels = Array.isArray(profile.cachedModels) ? profile.cachedModels : [];
    renderModelPicker();
    applyTheme();
  }

  function renderModelPicker() {
    const wrap = els['model-picker-wrap'];
    const list = els['model-list'];
    if (!state.fetchedModels.length) {
      wrap.classList.add('hidden');
      return;
    }
    wrap.classList.remove('hidden');
    const q = els['model-filter-input'].value.trim().toLowerCase();
    const currentModel = els['input-model'].value.trim();

    const filtered = state.fetchedModels.filter((m) => {
      if (state.freeOnlyFilter && !m.isFree) return false;
      if (!q) return true;
      return m.id.toLowerCase().includes(q) || (m.label || '').toLowerCase().includes(q);
    });

    els['btn-filter-free'].classList.toggle('active', state.freeOnlyFilter);

    if (!filtered.length) {
      list.innerHTML = `<div class="history-empty" style="padding:12px">No matching models</div>`;
      return;
    }

    list.innerHTML = filtered.slice(0, 80).map((m) => `
      <button class="model-option ${m.id === currentModel ? 'selected' : ''}" type="button" data-pick-model="${window.SaraMarkdown.escapeHtml(m.id)}">
        <span class="model-option-id">${window.SaraMarkdown.escapeHtml(m.id)}</span>
        ${m.isFree ? '<span class="free-tag">free</span>' : ''}
      </button>
    `).join('');
  }

  function saveCurrentProfile() {
    const profile = getEditingProfile();
    if (!profile) return;
    const baseUrl = els['input-base-url'].value.trim();
    const modelId = els['input-model'].value.trim();
    if (!baseUrl.startsWith('https://')) {
      showToast('Base URL must start with https://', 'error');
      return;
    }
    const payload = {
      id: profile.id,
      label: profile.providerType === 'custom'
        ? (els['input-label'].value.trim() || 'Custom')
        : profile.label,
      providerType: profile.providerType,
      baseUrl,
      modelId,
      systemPrompt: els['input-system-prompt'].value,
      temperature: Number(els['input-temp'].value || 0.7),
      activate: true,
      clearKey: state.clearKeyPending,
    };
    const typedKey = els['input-api-key'].value.trim();
    if (typedKey) payload.apiKey = typedKey;

    state.clearKeyPending = false;
    native && native.saveProfile(JSON.stringify(payload));
    haptic('success');
    closeSettingsSheet();
  }

  function savePrefs() {
    native && native.savePreferences(JSON.stringify(state.preferences));
    applyTheme();
  }

  function openConvOptions(convId) {
    const conv = state.conversations.find((c) => c.id === convId);
    if (!conv) return;
    openModal({
      title: conv.title,
      message: `${conv.pinned ? 'Pinned conversation' : 'Local conversation'}`,
      confirmText: 'Rename',
      onConfirm: () => {
        openModal({
          title: 'Rename chat',
          inputValue: conv.title,
          confirmText: 'Save',
          onConfirm: (val) => {
            if (val && val.trim()) {
              native && native.renameConversation(conv.id, val.trim());
            }
          },
        });
      },
    });
    // Inject Pin & Delete quick buttons directly into the message area cleanly
    const msgEl = els['modal-message'];
    msgEl.classList.remove('hidden');
    msgEl.innerHTML = `
      <div class="context-actions">
        <button class="menu-row" type="button" data-ctx-pin="${conv.id}">
          <span class="mini-icon">${window.SaraIcons.pin}</span>
          <span>${conv.pinned ? 'Unpin chat' : 'Pin chat'}</span>
        </button>
        <button class="menu-row danger-text" type="button" data-ctx-delete="${conv.id}">
          <span class="mini-icon">${window.SaraIcons.trash}</span>
          <span>Delete chat</span>
        </button>
      </div>
    `;
  }

  /* Native Bridge Event Bus */
  window.__saraBridge = {
    onEvent(envelope) {
      if (!envelope || !envelope.type) return;
      const { type, payload } = envelope;

      switch (type) {
        case 'insets': {
          const root = document.documentElement.style;
          root.setProperty('--safe-top', `${payload.top || 0}px`);
          root.setProperty('--safe-bottom', `${payload.bottom || 0}px`);
          root.setProperty('--kb-height', `${payload.ime || 0}px`);
          state.systemDark = !!payload.systemDark;
          applyTheme();
          if (payload.ime > 0 && state.messages.length && !state.userScrolledUp) {
            setTimeout(() => scrollToBottom(false), 60);
          }
          break;
        }
        case 'bootstrap':
          state.profiles = payload.profiles || [];
          state.conversations = payload.conversations || [];
          if (payload.preferences) state.preferences = payload.preferences;
          applyTheme();
          updateHeader();
          renderHistory();
          renderMessages();
          break;
        case 'profiles':
          state.profiles = payload.items || [];
          updateHeader();
          if (state.settingsOpen) renderSettingsSheet();
          if (payload.toast) showToast(payload.toast);
          break;
        case 'conversations':
          state.conversations = payload.items || [];
          renderHistory();
          break;
        case 'messages':
          state.activeConversationId = payload.conversationId;
          state.messages = payload.items || [];
          state.userScrolledUp = false;
          renderMessages();
          renderHistory();
          scrollToBottom(false);
          closeDrawer();
          break;
        case 'messageSaved':
          if (payload.conversation) {
            state.activeConversationId = payload.conversation.id;
          }
          if (payload.message) {
            state.messages.push(payload.message);
            renderMessages();
            scrollToBottom(true);
          }
          break;
        case 'streamStart':
          if (payload.requestId !== state.streamingRequestId) return;
          if (payload.conversation) state.activeConversationId = payload.conversation.id;
          state.streamingMessageId = payload.messageId;
          state.messages.push({
            id: payload.messageId,
            conversationId: payload.conversationId,
            role: 'assistant',
            content: '',
            reasoning: '',
            status: 'streaming',
            timestamp: payload.timestamp,
          });
          renderMessages();
          scrollToBottom(true);
          updateComposerState();
          break;
        case 'streamDelta': {
          if (payload.requestId !== state.streamingRequestId) return;
          const msg = state.messages.find((m) => m.id === payload.messageId);
          if (!msg) return;
          if (payload.content) msg.content += payload.content;
          if (payload.reasoning) msg.reasoning += payload.reasoning;
          scheduleStreamRender();
          break;
        }
        case 'streamDone': {
          if (state.streamingRaf) cancelAnimationFrame(state.streamingRaf);
          state.streamDirty = false;
          state.streamingRequestId = null;
          state.streamingMessageId = null;
          if (payload.message) {
            const idx = state.messages.findIndex((m) => m.id === payload.message.id);
            if (idx !== -1) state.messages[idx] = payload.message;
            else state.messages.push(payload.message);
          }
          if (payload.conversations) {
            state.conversations = payload.conversations;
            renderHistory();
          }
          renderMessages();
          updateComposerState();
          if (state.preferences.autoScroll && !state.userScrolledUp) scrollToBottom(false);
          break;
        }
        case 'streamError': {
          if (state.streamingRaf) cancelAnimationFrame(state.streamingRaf);
          state.streamDirty = false;
          state.streamingRequestId = null;
          state.streamingMessageId = null;
          if (payload.message) {
            const idx = state.messages.findIndex((m) => m.id === payload.message.id);
            if (idx !== -1) state.messages[idx] = payload.message;
            else state.messages.push(payload.message);
          } else if (payload.error) {
            showToast(payload.error, 'error');
            if (payload.needsSetup) openSettingsSheet();
          }
          renderMessages();
          updateComposerState();
          break;
        }
        case 'modelsResult': {
          els['btn-fetch-models'].classList.remove('spinning');
          els['fetch-models-label'].textContent = 'Fetch models';
          if (payload.ok) {
            state.fetchedModels = payload.models || [];
            els['models-error'].classList.add('hidden');
            const prof = state.profiles.find((p) => p.id === payload.profileId);
            if (prof) prof.cachedModels = state.fetchedModels;
            renderModelPicker();
            showToast(`Loaded ${state.fetchedModels.length} models`);
          } else {
            els['models-error'].textContent = payload.error || 'Could not fetch models';
            els['models-error'].classList.remove('hidden');
          }
          break;
        }
        case 'attachmentAdded':
          if (payload && payload.name) {
            state.attachments.push(payload);
            renderAttachments();
            haptic('light');
          }
          break;
        case 'preferences':
          state.preferences = payload;
          applyTheme();
          break;
        case 'toast':
          showToast(payload.message, payload.kind || 'info');
          break;
        case 'backPressed':
          closeAllOverlays();
          break;
      }
    },
  };

  function bindEvents() {
    els['btn-menu'].addEventListener('click', openDrawer);
    els['btn-model-pill'].addEventListener('click', () => openSettingsSheet());
    els['setup-banner-btn'].addEventListener('click', () => openSettingsSheet());
    els['btn-new-chat'].addEventListener('click', startNewChat);
    els['btn-drawer-new'].addEventListener('click', startNewChat);
    els['btn-drawer-settings'].addEventListener('click', () => openSettingsSheet());
    els['btn-close-settings'].addEventListener('click', () => closeSettingsSheet());
    els.scrim.addEventListener('click', closeAllOverlays);

    els['btn-quick-theme'].addEventListener('click', () => {
      const order = ['system', 'light', 'dark'];
      const next = order[(order.indexOf(state.preferences.themeMode) + 1) % order.length];
      state.preferences.themeMode = next;
      savePrefs();
      showToast(`Theme: ${next}`);
    });

    els['starter-chips'].addEventListener('click', (e) => {
      const chip = e.target.closest('[data-prompt]');
      if (!chip) return;
      triggerSend(chip.getAttribute('data-prompt'));
    });

    els['composer-input'].addEventListener('input', () => {
      autoResizeComposer();
      updateComposerState();
    });

    els['composer-input'].addEventListener('keydown', (e) => {
      if (e.key === 'Enter' && !e.shiftKey) {
        e.preventDefault();
        triggerSend();
      }
    });

    els['btn-send'].addEventListener('click', () => triggerSend());

    els['btn-attach'].addEventListener('click', () => {
      state.attachMenuOpen = !state.attachMenuOpen;
      els['attach-menu'].classList.toggle('hidden', !state.attachMenuOpen);
      notifyModalState();
    });

    els['btn-pick-image'].addEventListener('click', () => {
      closeAttachMenu();
      native && native.openImagePicker();
    });

    els['btn-pick-doc'].addEventListener('click', () => {
      closeAttachMenu();
      native && native.openDocumentPicker();
    });

    els['attach-strip'].addEventListener('click', (e) => {
      const btn = e.target.closest('[data-remove-att]');
      if (!btn) return;
      const idx = Number(btn.getAttribute('data-remove-att'));
      state.attachments.splice(idx, 1);
      renderAttachments();
    });

    els['chat-scroll'].addEventListener('scroll', () => {
      const el = els['chat-scroll'];
      const dist = el.scrollHeight - el.scrollTop - el.clientHeight;
      state.userScrolledUp = dist > 90;
      els['btn-scroll-bottom'].classList.toggle('hidden', dist < 140 || !state.messages.length);
    });

    els['btn-scroll-bottom'].addEventListener('click', () => {
      state.userScrolledUp = false;
      scrollToBottom(true);
    });

    // Message delegated actions (copy code, copy msg, edit, regenerate, retry, ext link)
    els['messages-list'].addEventListener('click', (e) => {
      const extLink = e.target.closest('[data-ext-link]');
      if (extLink) {
        e.preventDefault();
        native && native.openExternalUrl(extLink.getAttribute('data-ext-link'));
        return;
      }

      const copyCodeBtn = e.target.closest('[data-copy-code]');
      if (copyCodeBtn) {
        const code = decodeURIComponent(copyCodeBtn.getAttribute('data-copy-code'));
        native && native.copyText(code);
        return;
      }

      const actionBtn = e.target.closest('[data-action]');
      if (!actionBtn) return;
      const action = actionBtn.getAttribute('data-action');

      if (action === 'open-settings') {
        openSettingsSheet();
        return;
      }

      const idx = Number(actionBtn.getAttribute('data-msg-index'));
      const msg = state.messages[idx];
      if (!msg) return;

      if (action === 'copy') {
        const clean = msg.role === 'assistant'
          ? window.SaraMarkdown.extractThinking(msg.content).content || msg.content
          : msg.content;
        native && native.copyText(clean);
      } else if (action === 'edit') {
        state.pendingTruncateTimestamp = msg.timestamp;
        els['composer-input'].value = msg.content || '';
        autoResizeComposer();
        updateComposerState();
        els['composer-input'].focus();
        state.messages = state.messages.slice(0, idx);
        renderMessages();
        showToast('Edit your message and send');
      } else if (action === 'regenerate' || action === 'retry') {
        const cutTs = msg.timestamp;
        state.messages = state.messages.slice(0, idx);
        renderMessages();
        triggerSend('', { regenerate: true, truncateFromTimestamp: cutTs, force: true });
      }
    });

    // Drawer search & history clicks
    els['history-search'].addEventListener('input', () => {
      const q = els['history-search'].value;
      els['btn-clear-search'].classList.toggle('hidden', !q);
      clearTimeout(state.searchTimer);
      state.searchTimer = setTimeout(() => {
        native && native.listConversations(q);
      }, 140);
    });

    els['btn-clear-search'].addEventListener('click', () => {
      els['history-search'].value = '';
      els['btn-clear-search'].classList.add('hidden');
      native && native.listConversations('');
    });

    els['history-list'].addEventListener('click', (e) => {
      const moreBtn = e.target.closest('[data-conv-menu]');
      if (moreBtn) {
        e.stopPropagation();
        openConvOptions(moreBtn.getAttribute('data-conv-menu'));
        return;
      }
      const item = e.target.closest('[data-conv-id]');
      if (!item) return;
      const convId = item.getAttribute('data-conv-id');
      if (convId === state.activeConversationId) {
        closeDrawer();
        return;
      }
      native && native.loadConversation(convId);
    });

    // Settings sheet interactions
    els['provider-tabs'].addEventListener('click', (e) => {
      const btn = e.target.closest('[data-provider-id]');
      if (!btn) return;
      state.editingProfileId = btn.getAttribute('data-provider-id');
      state.clearKeyPending = false;
      renderSettingsSheet();
    });

    els['btn-opencode-alt'].addEventListener('click', () => {
      els['input-base-url'].value = 'https://opencode.ai/zen/v1';
      showToast('Switched URL to legacy Zen');
    });

    els['btn-toggle-key'].addEventListener('click', () => {
      state.keyVisible = !state.keyVisible;
      els['input-api-key'].type = state.keyVisible ? 'text' : 'password';
      els['btn-toggle-key'].innerHTML = state.keyVisible ? window.SaraIcons.eyeOff : window.SaraIcons.eye;
    });

    els['btn-clear-key'].addEventListener('click', () => {
      state.clearKeyPending = true;
      els['saved-key-badge'].classList.add('hidden');
      els['btn-clear-key'].classList.add('hidden');
      els['input-api-key'].value = '';
      showToast('Key will be removed when you save');
    });

    els['btn-fetch-models'].addEventListener('click', () => {
      const profile = getEditingProfile();
      if (!profile) return;
      const baseUrl = els['input-base-url'].value.trim();
      if (!baseUrl.startsWith('https://')) {
        els['models-error'].textContent = 'Enter a valid https:// base URL first.';
        els['models-error'].classList.remove('hidden');
        return;
      }
      els['models-error'].classList.add('hidden');
      els['btn-fetch-models'].classList.add('spinning');
      els['fetch-models-label'].textContent = 'Fetching...';
      native && native.fetchModels(`models_${Date.now()}`, JSON.stringify({
        profileId: profile.id,
        baseUrl,
        providerType: profile.providerType,
        apiKey: els['input-api-key'].value.trim(),
      }));
    });

    els['model-filter-input'].addEventListener('input', renderModelPicker);
    els['btn-filter-free'].addEventListener('click', () => {
      state.freeOnlyFilter = !state.freeOnlyFilter;
      renderModelPicker();
    });

    els['model-list'].addEventListener('click', (e) => {
      const opt = e.target.closest('[data-pick-model]');
      if (!opt) return;
      els['input-model'].value = opt.getAttribute('data-pick-model');
      renderModelPicker();
      haptic('light');
    });

    els['btn-save-profile'].addEventListener('click', saveCurrentProfile);

    els['theme-segmented'].addEventListener('click', (e) => {
      const btn = e.target.closest('[data-theme-choice]');
      if (!btn) return;
      state.preferences.themeMode = btn.getAttribute('data-theme-choice');
      savePrefs();
    });

    els['font-segmented'].addEventListener('click', (e) => {
      const btn = e.target.closest('[data-font-choice]');
      if (!btn) return;
      state.preferences.fontScale = btn.getAttribute('data-font-choice');
      savePrefs();
    });

    els['input-temp'].addEventListener('input', () => {
      els['temp-value'].textContent = Number(els['input-temp'].value).toFixed(1);
    });

    els['toggle-streaming'].addEventListener('change', () => {
      state.preferences.streaming = els['toggle-streaming'].checked;
      savePrefs();
    });

    els['toggle-autoscroll'].addEventListener('change', () => {
      state.preferences.autoScroll = els['toggle-autoscroll'].checked;
      savePrefs();
    });

    els['btn-clear-history'].addEventListener('click', () => {
      openModal({
        title: 'Clear all chats?',
        message: 'This permanently deletes all saved conversations on this device. Your API keys remain safe.',
        confirmText: 'Delete all',
        danger: true,
        onConfirm: () => {
          native && native.clearAllConversations();
          startNewChat();
          showToast('All chats cleared');
        },
      });
    });

    // Modal handlers
    els['btn-modal-cancel'].addEventListener('click', closeModal);
    els['btn-modal-confirm'].addEventListener('click', () => {
      const handler = state.modalHandler;
      const val = els['modal-input'].classList.contains('hidden') ? null : els['modal-input'].value;
      closeModal();
      if (handler) handler(val);
    });

    els['modal-message'].addEventListener('click', (e) => {
      const pinBtn = e.target.closest('[data-ctx-pin]');
      if (pinBtn) {
        const id = pinBtn.getAttribute('data-ctx-pin');
        const c = state.conversations.find((item) => item.id === id);
        if (c) native && native.togglePinConversation(id, !c.pinned);
        closeModal();
        return;
      }
      const delBtn = e.target.closest('[data-ctx-delete]');
      if (delBtn) {
        const id = delBtn.getAttribute('data-ctx-delete');
        closeModal();
        native && native.deleteConversation(id);
        if (state.activeConversationId === id) {
          state.activeConversationId = null;
          state.messages = [];
          renderMessages();
        }
        showToast('Chat deleted');
      }
    });
  }

  function init() {
    cacheElements();
    window.hydrateIcons(document);
    bindEvents();
    applyTheme();
    updateComposerState();
    if (native && native.bootstrap) {
      native.bootstrap();
    }
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();
