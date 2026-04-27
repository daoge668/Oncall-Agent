class SuperBizAgentApp {
    constructor() {
        this.apiBaseUrl = `${window.location.origin}/api`;
        this.token = localStorage.getItem('accessToken') || '';
        this.user = JSON.parse(localStorage.getItem('currentUser') || 'null');
        this.currentMode = 'quick';
        this.sessionId = null;
        this.isStreaming = false;
        this.sessions = [];
        this.currentChatHistory = [];

        this.initializeElements();
        this.createAuthView();
        this.bindEvents();
        this.initMarkdown();
        this.bootstrap();
    }

    initializeElements() {
        this.sidebar = document.querySelector('.sidebar');
        this.newChatBtn = document.getElementById('newChatBtn');
        this.aiOpsSidebarBtn = document.getElementById('aiOpsSidebarBtn');
        this.messageInput = document.getElementById('messageInput');
        this.sendButton = document.getElementById('sendButton');
        this.toolsBtn = document.getElementById('toolsBtn');
        this.toolsMenu = document.getElementById('toolsMenu');
        this.uploadFileItem = document.getElementById('uploadFileItem');
        this.modeSelectorBtn = document.getElementById('modeSelectorBtn');
        this.modeDropdown = document.getElementById('modeDropdown');
        this.currentModeText = document.getElementById('currentModeText');
        this.fileInput = document.getElementById('fileInput');
        this.chatMessages = document.getElementById('chatMessages');
        this.loadingOverlay = document.getElementById('loadingOverlay');
        this.chatContainer = document.querySelector('.chat-container');
        this.welcomeGreeting = document.getElementById('welcomeGreeting');
        this.chatHistoryList = document.getElementById('chatHistoryList');
    }

    createAuthView() {
        const userBar = document.createElement('div');
        userBar.className = 'user-bar';
        userBar.innerHTML = `
            <span id="currentUserName"></span>
            <button id="logoutBtn" class="logout-btn" type="button">Logout</button>
        `;
        this.sidebar.appendChild(userBar);
        this.currentUserName = document.getElementById('currentUserName');
        this.logoutBtn = document.getElementById('logoutBtn');

        const authOverlay = document.createElement('div');
        authOverlay.className = 'auth-overlay';
        authOverlay.id = 'authOverlay';
        authOverlay.innerHTML = `
            <form class="auth-panel" id="authForm">
                <h1>SuperBizAgent</h1>
                <div class="auth-tabs">
                    <button type="button" class="auth-tab active" data-mode="login">Login</button>
                    <button type="button" class="auth-tab" data-mode="register">Register</button>
                </div>
                <input id="authUsername" autocomplete="username" placeholder="Username" required minlength="3" maxlength="64">
                <input id="authPassword" autocomplete="current-password" placeholder="Password" required minlength="6" maxlength="128" type="password">
                <input id="authNickname" placeholder="Nickname" maxlength="64">
                <button id="authSubmit" class="auth-submit" type="submit">Login</button>
                <div id="authError" class="auth-error"></div>
            </form>
        `;
        document.body.appendChild(authOverlay);

        this.authOverlay = document.getElementById('authOverlay');
        this.authForm = document.getElementById('authForm');
        this.authTabs = [...document.querySelectorAll('.auth-tab')];
        this.authUsername = document.getElementById('authUsername');
        this.authPassword = document.getElementById('authPassword');
        this.authNickname = document.getElementById('authNickname');
        this.authSubmit = document.getElementById('authSubmit');
        this.authError = document.getElementById('authError');
        this.authMode = 'login';
        this.setAuthMode('login');
    }

    bindEvents() {
        this.newChatBtn?.addEventListener('click', () => this.newChat());
        this.aiOpsSidebarBtn?.addEventListener('click', () => this.triggerAIOps());
        this.sendButton?.addEventListener('click', () => this.sendMessage());
        this.messageInput?.addEventListener('keydown', (event) => {
            if (event.key === 'Enter' && !event.shiftKey) {
                event.preventDefault();
                this.sendMessage();
            }
        });
        this.toolsBtn?.addEventListener('click', (event) => {
            event.stopPropagation();
            this.toolsBtn.closest('.tools-btn-wrapper')?.classList.toggle('active');
        });
        document.addEventListener('click', () => {
            this.toolsBtn?.closest('.tools-btn-wrapper')?.classList.remove('active');
            this.modeSelectorBtn?.closest('.mode-selector-wrapper')?.classList.remove('active');
        });
        this.uploadFileItem?.addEventListener('click', () => {
            this.fileInput?.click();
            this.toolsBtn.closest('.tools-btn-wrapper')?.classList.remove('active');
        });
        this.fileInput?.addEventListener('change', (event) => this.handleFileSelect(event));
        this.modeSelectorBtn?.addEventListener('click', (event) => {
            event.stopPropagation();
            this.modeSelectorBtn.closest('.mode-selector-wrapper')?.classList.toggle('active');
        });
        document.querySelectorAll('.dropdown-item').forEach(item => {
            item.addEventListener('click', (event) => {
                event.stopPropagation();
                this.selectMode(item.dataset.mode);
            });
        });
        this.authTabs.forEach(tab => tab.addEventListener('click', () => this.setAuthMode(tab.dataset.mode)));
        this.authForm.addEventListener('submit', (event) => this.submitAuth(event));
        this.logoutBtn.addEventListener('click', () => this.logout());
    }

    initMarkdown() {
        if (window.marked) {
            marked.setOptions({ breaks: true, gfm: true });
        }
    }

    async bootstrap() {
        if (!this.token) {
            this.showAuth();
            return;
        }
        try {
            const response = await this.apiFetch('/auth/me');
            this.user = response.data;
            this.persistAuth(this.token, this.user);
            this.hideAuth();
            await this.loadSessions();
            this.newChat();
        } catch {
            this.clearAuth();
            this.showAuth();
        }
    }

    setAuthMode(mode) {
        this.authMode = mode;
        this.authTabs.forEach(tab => tab.classList.toggle('active', tab.dataset.mode === mode));
        this.authNickname.style.display = mode === 'register' ? 'block' : 'none';
        this.authSubmit.textContent = mode === 'register' ? 'Register' : 'Login';
        this.authError.textContent = '';
    }

    async submitAuth(event) {
        event.preventDefault();
        this.authError.textContent = '';
        this.authSubmit.disabled = true;
        try {
            const payload = {
                username: this.authUsername.value.trim(),
                password: this.authPassword.value
            };
            if (this.authMode === 'register') {
                payload.nickname = this.authNickname.value.trim();
                const registerResult = await this.rawFetch('/auth/register', payload);
                if (registerResult.code !== 200) {
                    throw new Error(registerResult.message || 'Register failed');
                }
                this.setAuthMode('login');
                this.showNotification('Registered. Please login.', 'success');
                return;
            }

            const loginResult = await this.rawFetch('/auth/login', payload);
            if (loginResult.code !== 200 || !loginResult.data?.accessToken) {
                throw new Error(loginResult.message || 'Login failed');
            }
            this.persistAuth(loginResult.data.accessToken, loginResult.data.user);
            this.hideAuth();
            await this.loadSessions();
            this.newChat();
        } catch (error) {
            this.authError.textContent = error.message;
        } finally {
            this.authSubmit.disabled = false;
        }
    }

    async logout() {
        try {
            if (this.token) {
                await this.apiFetch('/auth/logout', { method: 'POST' });
            }
        } catch {
            // Token cleanup is local even when the server is unavailable.
        }
        this.clearAuth();
        this.sessions = [];
        this.renderChatHistory();
        this.clearCurrentChat();
        this.showAuth();
    }

    persistAuth(token, user) {
        this.token = token;
        this.user = user;
        localStorage.setItem('accessToken', token);
        localStorage.setItem('currentUser', JSON.stringify(user));
        this.currentUserName.textContent = user?.nickname || user?.username || '';
    }

    clearAuth() {
        this.token = '';
        this.user = null;
        localStorage.removeItem('accessToken');
        localStorage.removeItem('currentUser');
        this.currentUserName.textContent = '';
    }

    showAuth() {
        this.authOverlay.classList.add('visible');
    }

    hideAuth() {
        this.authOverlay.classList.remove('visible');
    }

    async rawFetch(path, body, options = {}) {
        const response = await fetch(`${this.apiBaseUrl}${path}`, {
            method: options.method || 'POST',
            headers: {
                'Content-Type': 'application/json',
                ...(options.headers || {})
            },
            body: body ? JSON.stringify(body) : undefined
        });
        return response.json();
    }

    async apiFetch(path, options = {}) {
        const headers = {
            ...(options.body instanceof FormData ? {} : { 'Content-Type': 'application/json' }),
            ...(options.headers || {}),
            Authorization: `Bearer ${this.token}`
        };
        const response = await fetch(`${this.apiBaseUrl}${path}`, { ...options, headers });
        if (response.status === 401 || response.status === 403) {
            this.clearAuth();
            this.showAuth();
            throw new Error('Unauthorized');
        }
        const contentType = response.headers.get('content-type') || '';
        const data = contentType.includes('application/json') ? await response.json() : await response.text();
        if (data?.code && data.code !== 200) {
            throw new Error(data.message || 'Request failed');
        }
        return data;
    }

    async loadSessions() {
        const result = await this.apiFetch('/chat/sessions');
        this.sessions = result.data || [];
        this.renderChatHistory();
    }

    renderChatHistory() {
        if (!this.chatHistoryList) return;
        this.chatHistoryList.innerHTML = '';
        this.sessions.forEach(session => {
            const item = document.createElement('div');
            item.className = 'history-item';
            item.dataset.historyId = session.id;
            item.innerHTML = `
                <div class="history-item-content">
                    <span class="history-item-title">${this.escapeHtml(session.title || 'New chat')}</span>
                </div>
                <button class="history-item-delete" data-history-id="${session.id}" title="Delete">
                    <svg viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">
                        <path d="M18 6L6 18M6 6L18 18" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>
                    </svg>
                </button>
            `;
            item.addEventListener('click', event => {
                if (!event.target.closest('.history-item-delete')) {
                    this.loadChatHistory(session.id);
                }
            });
            item.querySelector('.history-item-delete').addEventListener('click', event => {
                event.stopPropagation();
                this.deleteChatHistory(session.id);
            });
            this.chatHistoryList.appendChild(item);
        });
    }

    async loadChatHistory(sessionId) {
        if (this.isStreaming) return;
        const result = await this.apiFetch(`/chat/sessions/${encodeURIComponent(sessionId)}/messages`);
        this.sessionId = sessionId;
        this.currentChatHistory = [];
        this.chatMessages.innerHTML = '';
        (result.data || []).forEach(message => {
            const type = message.role === 'assistant' ? 'assistant' : 'user';
            this.addMessage(type, message.content, false, false);
        });
        this.checkAndSetCentered();
        this.renderChatHistory();
    }

    async deleteChatHistory(sessionId) {
        await this.apiFetch(`/chat/sessions/${encodeURIComponent(sessionId)}`, { method: 'DELETE' });
        if (this.sessionId === sessionId) {
            this.newChat();
        }
        await this.loadSessions();
    }

    newChat() {
        if (this.isStreaming) {
            this.showNotification('Wait for the current response to finish.', 'warning');
            return;
        }
        this.sessionId = null;
        this.clearCurrentChat();
    }

    clearCurrentChat() {
        this.currentChatHistory = [];
        if (this.chatMessages) this.chatMessages.innerHTML = '';
        if (this.messageInput) this.messageInput.value = '';
        this.currentMode = 'quick';
        this.updateUI();
        this.checkAndSetCentered();
    }

    selectMode(mode) {
        if (!mode || this.isStreaming) return;
        this.currentMode = mode;
        this.updateUI();
        this.modeSelectorBtn.closest('.mode-selector-wrapper')?.classList.remove('active');
    }

    updateUI() {
        if (this.currentModeText) {
            this.currentModeText.textContent = this.currentMode === 'stream' ? 'Stream' : 'Quick';
        }
        document.querySelectorAll('.dropdown-item').forEach(item => {
            item.classList.toggle('active', item.dataset.mode === this.currentMode);
        });
        if (this.sendButton) this.sendButton.disabled = this.isStreaming;
        if (this.messageInput) this.messageInput.disabled = this.isStreaming || !this.token;
    }

    async sendMessage() {
        if (this.isStreaming || !this.messageInput) return;
        const message = this.messageInput.value.trim();
        if (!message) return;
        this.messageInput.value = '';
        this.addMessage('user', message, false, true);
        this.isStreaming = true;
        this.updateUI();
        const loading = this.currentMode === 'quick' ? this.addLoadingMessage('Thinking...') : null;
        try {
            if (this.currentMode === 'stream') {
                await this.sendStreamMessage(message);
            } else {
                await this.sendQuickMessage(message, loading);
            }
            await this.loadSessions();
        } catch (error) {
            if (loading?.parentNode) loading.parentNode.removeChild(loading);
            this.addMessage('assistant', `Error: ${error.message}`, false, true);
        } finally {
            this.isStreaming = false;
            this.updateUI();
        }
    }

    async sendQuickMessage(message, loading) {
        const result = await this.apiFetch('/chat', {
            method: 'POST',
            body: JSON.stringify({ Id: this.sessionId, Question: message })
        });
        if (loading?.parentNode) loading.parentNode.removeChild(loading);
        const chatResponse = result.data;
        if (!chatResponse?.success) {
            throw new Error(chatResponse?.errorMessage || 'Chat failed');
        }
        this.sessionId = chatResponse.sessionId;
        this.addMessage('assistant', chatResponse.answer || '', false, true);
    }

    async sendStreamMessage(message) {
        const response = await fetch(`${this.apiBaseUrl}/chat_stream`, {
            method: 'POST',
            headers: {
                'Content-Type': 'application/json',
                Authorization: `Bearer ${this.token}`
            },
            body: JSON.stringify({ Id: this.sessionId, Question: message })
        });
        if (response.status === 401 || response.status === 403) {
            this.clearAuth();
            this.showAuth();
            throw new Error('Unauthorized');
        }
        if (!response.ok) throw new Error(`HTTP ${response.status}`);

        const assistantElement = this.addMessage('assistant', '', true, false);
        let fullResponse = '';
        await this.readSse(response, messageData => {
            if (messageData.type === 'session') {
                this.sessionId = messageData.data;
            } else if (messageData.type === 'content') {
                fullResponse += messageData.data || '';
                this.updateStreamingMessage(assistantElement, fullResponse);
            } else if (messageData.type === 'status') {
                this.appendMessageStatus(assistantElement, messageData.data || '');
            } else if (messageData.type === 'done') {
                if (messageData.data) this.sessionId = messageData.data;
                this.handleStreamComplete(assistantElement, fullResponse);
            } else if (messageData.type === 'error') {
                throw new Error(messageData.data || 'Stream failed');
            }
        });
    }

    async readSse(response, onMessage) {
        const reader = response.body.getReader();
        const decoder = new TextDecoder();
        let buffer = '';
        try {
            while (true) {
                const { done, value } = await reader.read();
                if (done) break;
                buffer += decoder.decode(value, { stream: true });
                const lines = buffer.split('\n');
                buffer = lines.pop() || '';
                for (const line of lines) {
                    if (!line.startsWith('data:')) continue;
                    const raw = line.substring(5).trim();
                    if (!raw || raw === '[DONE]') continue;
                    onMessage(JSON.parse(raw));
                }
            }
        } finally {
            reader.releaseLock();
        }
    }

    addMessage(type, content, isStreaming = false, saveToCurrent = true) {
        const messageDiv = document.createElement('div');
        messageDiv.className = `message ${type}`;
        if (type === 'assistant') {
            const avatar = document.createElement('div');
            avatar.className = 'message-avatar';
            avatar.innerHTML = `<svg width="20" height="20" viewBox="0 0 24 24" fill="none"><path d="M12 2L15.09 8.26L22 9.27L17 14.14L18.18 21.02L12 17.77L5.82 21.02L7 14.14L2 9.27L8.91 8.26L12 2Z" fill="white"/></svg>`;
            messageDiv.appendChild(avatar);
        }
        const wrapper = document.createElement('div');
        wrapper.className = 'message-content-wrapper';
        const messageContent = document.createElement('div');
        messageContent.className = `message-content${isStreaming ? ' streaming' : ''}`;
        messageContent.innerHTML = isStreaming ? '' : this.renderMarkdown(content);
        wrapper.appendChild(messageContent);
        messageDiv.appendChild(wrapper);
        this.chatMessages.appendChild(messageDiv);
        this.highlightCodeBlocks(messageContent);
        this.scrollToBottom();
        this.checkAndSetCentered();

        if (saveToCurrent && content) {
            this.currentChatHistory.push({ type, content, timestamp: new Date().toISOString() });
        }
        return messageDiv;
    }

    addLoadingMessage(text) {
        return this.addMessage('assistant', `<span class="loading-spinner-icon">...</span> ${this.escapeHtml(text)}`, false, false);
    }

    updateStreamingMessage(messageElement, content) {
        const contentEl = messageElement.querySelector('.message-content');
        contentEl.classList.add('streaming');
        contentEl.textContent = content;
        this.scrollToBottom();
    }

    appendMessageStatus(messageElement, text) {
        if (!messageElement || !text) return;
        const wrapper = messageElement.querySelector('.message-content-wrapper');
        if (!wrapper) return;

        let statusList = wrapper.querySelector('.message-status-list');
        if (!statusList) {
            statusList = document.createElement('div');
            statusList.className = 'message-status-list';
            wrapper.appendChild(statusList);
        }

        const last = statusList.lastElementChild;
        if (last && last.textContent === text) return;

        const item = document.createElement('div');
        item.className = 'message-status-item';
        item.textContent = text;
        statusList.appendChild(item);

        while (statusList.children.length > 5) {
            statusList.removeChild(statusList.firstElementChild);
        }
        this.scrollToBottom();
    }

    handleStreamComplete(messageElement, content) {
        const contentEl = messageElement.querySelector('.message-content');
        contentEl.classList.remove('streaming');
        contentEl.innerHTML = this.renderMarkdown(content);
        this.highlightCodeBlocks(contentEl);
        this.currentChatHistory.push({ type: 'assistant', content, timestamp: new Date().toISOString() });
        this.scrollToBottom();
    }

    async handleFileSelect(event) {
        const file = event.target.files?.[0];
        if (!file) return;
        this.showUploadOverlay(true, file.name);
        try {
            const formData = new FormData();
            formData.append('file', file);
            await this.apiFetch('/upload', { method: 'POST', body: formData });
            this.showNotification('File uploaded.', 'success');
        } catch (error) {
            this.showNotification(error.message, 'error');
        } finally {
            this.showUploadOverlay(false);
            event.target.value = '';
        }
    }

    async triggerAIOps() {
        if (this.isStreaming) return;
        this.newChat();
        this.isStreaming = true;
        this.updateUI();
        const loading = this.addLoadingMessage('Analyzing...');
        try {
            const response = await fetch(`${this.apiBaseUrl}/ai_ops`, {
                method: 'POST',
                headers: { Authorization: `Bearer ${this.token}` }
            });
            if (response.status === 401 || response.status === 403) {
                this.clearAuth();
                this.showAuth();
                throw new Error('Unauthorized');
            }
            let full = '';
            await this.readSse(response, message => {
                if (message.type === 'content') {
                    full += message.data || '';
                    this.updateStreamingMessage(loading, full);
                } else if (message.type === 'done') {
                    this.handleStreamComplete(loading, full);
                } else if (message.type === 'error') {
                    throw new Error(message.data || 'AI Ops failed');
                }
            });
        } catch (error) {
            this.handleStreamComplete(loading, `Error: ${error.message}`);
        } finally {
            this.isStreaming = false;
            this.updateUI();
        }
    }

    renderMarkdown(content) {
        if (!content) return '';
        if (!window.marked) return this.escapeHtml(content);
        try {
            return marked.parse(content);
        } catch {
            return this.escapeHtml(content);
        }
    }

    highlightCodeBlocks(container) {
        if (!window.hljs || !container) return;
        container.querySelectorAll('pre code').forEach(block => hljs.highlightElement(block));
    }

    checkAndSetCentered() {
        if (!this.chatMessages || !this.chatContainer) return;
        const hasMessages = this.chatMessages.querySelectorAll('.message').length > 0;
        this.chatContainer.classList.toggle('centered', !hasMessages);
    }

    scrollToBottom() {
        if (this.chatMessages) {
            this.chatMessages.scrollTop = this.chatMessages.scrollHeight;
        }
    }

    showNotification(message, type = 'info') {
        const notification = document.createElement('div');
        notification.className = 'notification';
        notification.textContent = message;
        const colors = { success: '#188038', error: '#d93025', warning: '#f9ab00', info: '#1a73e8' };
        notification.style.background = colors[type] || colors.info;
        document.body.appendChild(notification);
        setTimeout(() => {
            notification.style.animation = 'slideOut 0.3s ease';
            setTimeout(() => notification.remove(), 300);
        }, 3000);
    }

    showUploadOverlay(show, fileName = '') {
        if (!this.loadingOverlay) return;
        this.loadingOverlay.style.display = show ? 'flex' : 'none';
        const text = this.loadingOverlay.querySelector('.loading-text');
        const subtext = this.loadingOverlay.querySelector('.loading-subtext');
        if (text) text.textContent = show ? 'Uploading file...' : '';
        if (subtext) subtext.textContent = fileName;
    }

    escapeHtml(text) {
        const div = document.createElement('div');
        div.textContent = text ?? '';
        return div.innerHTML;
    }
}

document.addEventListener('DOMContentLoaded', () => {
    new SuperBizAgentApp();
});
