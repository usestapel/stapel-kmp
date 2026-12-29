package stapel.permissions.platform

// The browser APIs the platform reads, replaced on the page for one test and put back afterwards. The spec is
// JSON: { query: { <name>: "granted"|"denied"|"prompt"|"throw"|"hang" } | "absent", media: "grant"|"hang"|"absent"|
// <DOMException name>, notification: "absent" | { permission, answer }, geo: "grant"|<error code>|"absent",
// secure: bool, policyDeny: [feature] }. `__stub.calls` records what was called, `__stub.stopped` how many
// media tracks were stopped.

@JsFun(
    """(json) => {
    const spec = JSON.parse(json);
    const saved = [];
    const stub = { calls: [], stopped: 0 };
    globalThis.__stub = stub;
    const define = (target, name, value) => {
        saved.push([target, name, Object.getOwnPropertyDescriptor(target, name)]);
        Object.defineProperty(target, name, { configurable: true, writable: true, value });
    };
    if (spec.query !== undefined) {
        define(navigator, 'permissions', spec.query === 'absent' ? undefined : {
            query: (d) => {
                stub.calls.push('query:' + d.name);
                const s = spec.query[d.name];
                if (s === 'hang') return new Promise(() => {});
                if (s === 'throw' || s === undefined) return Promise.reject(new TypeError('unknown name'));
                return Promise.resolve({ state: s });
            },
        });
    }
    if (spec.media !== undefined) {
        define(navigator, 'mediaDevices', spec.media === 'absent' ? undefined : {
            getUserMedia: (c) => {
                stub.calls.push('getUserMedia:' + (c.video ? 'video' : 'audio'));
                if (spec.media === 'grant') {
                    return Promise.resolve({ getTracks: () => [{ stop: () => { stub.stopped++; } }] });
                }
                if (spec.media === 'hang') return new Promise(() => {});
                return Promise.reject(new DOMException('stub', spec.media));
            },
        });
    }
    if (spec.notification !== undefined) {
        if (spec.notification === 'absent') define(globalThis, 'Notification', undefined);
        else define(globalThis, 'Notification', {
            permission: spec.notification.permission,
            requestPermission: () => { stub.calls.push('requestPermission'); return Promise.resolve(spec.notification.answer); },
        });
    }
    if (spec.geo !== undefined) {
        define(navigator, 'geolocation', spec.geo === 'absent' ? undefined : {
            getCurrentPosition: (ok, fail) => {
                stub.calls.push('getCurrentPosition');
                setTimeout(() => (spec.geo === 'grant' ? ok({ coords: {} }) : fail({ code: spec.geo })), 0);
            },
        });
    }
    if (spec.secure !== undefined) define(globalThis, 'isSecureContext', spec.secure);
    if (spec.policyDeny !== undefined) {
        define(document, 'permissionsPolicy', { allowsFeature: (f) => spec.policyDeny.indexOf(f) < 0 });
    }
    stub.restore = () => {
        for (const [target, name, d] of saved.reverse()) {
            if (d) Object.defineProperty(target, name, d); else delete target[name];
        }
    };
}""",
)
internal external fun installStubs(json: String)

@JsFun("() => { if (globalThis.__stub) { globalThis.__stub.restore(); globalThis.__stub = undefined; } }")
internal external fun restoreStubs()

@JsFun("() => globalThis.__stub.calls.join(',')")
internal external fun stubCalls(): String

@JsFun("() => globalThis.__stub.stopped")
internal external fun stoppedTracks(): Int
