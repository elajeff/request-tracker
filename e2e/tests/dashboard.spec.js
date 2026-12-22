import { test, expect } from '@playwright/test';
import { api, createRequest, expand, loginApi, loginUi, csrfHeaders } from './auth.js';

async function seed(request, title) {
  await loginApi(request);
  return api(request, 'POST', '/api/requests', { title, description: 'Dashboard migration' });
}

test('queue loading, failed refresh and delayed search preserve newer state and edit drafts', async ({ page, request }) => {
  const row = await seed(request, 'dashboard-race original');
  await loginUi(page);
  const card = page.getByRole('article', { name: row.title, exact: true });
  await expand(card);
  await card.getByRole('button', { name: `Edit details for ${row.title}` }).click();
  await card.getByRole('textbox', { name: 'Title', exact: true }).fill('Unsaved title');
  await page.route('**/api/requests?*', route => route.fulfill({ status: 503, json: { detail: 'Queue unavailable' } }));
  await page.getByRole('button', { name: 'Refresh', exact: true }).click();
  await expect(page.getByRole('status').filter({ hasText: 'Queue unavailable' })).toBeVisible();
  await expect(card.getByRole('textbox', { name: 'Title', exact: true })).toHaveValue('Unsaved title');
  await expect(page.getByText('API unavailable', { exact: true })).toBeVisible();
  await page.unroute('**/api/requests?*');
  await page.getByRole('button', { name: 'Retry loading requests' }).click();
  await expect(page.getByRole('button', { name: 'Retry loading requests' })).toHaveCount(0);
  await expect(card.getByRole('textbox', { name: 'Title', exact: true })).toHaveValue('Unsaved title');
  const { promise: held, resolve: release } = Promise.withResolvers();
  const { promise: finished, resolve: finish } = Promise.withResolvers();
  await page.route('**/api/requests?*', async route => {
    if (new URL(route.request().url()).searchParams.get('q') === 'dashboard-race') {
      const response = await route.fetch();
      await held;
      await route.fulfill({ response }).catch(() => {});
      finish();
    } else await route.continue();
  });
  const dispatched = page.waitForRequest(r => new URL(r.url()).searchParams.get('q') === 'dashboard-race');
  await page.getByRole('searchbox', { name: 'Search requests' }).fill('dashboard-race');
  await dispatched;
  await expect(page.getByText('Loading requests…', { exact: true })).toBeVisible();
  await page.getByRole('searchbox', { name: 'Search requests' }).fill('dashboard-no-match');
  await expect(page.getByText('No matching requests', { exact: true })).toBeVisible();
  release();
  await finished;
  await expect(card).toHaveCount(0);
});

test('a request opens from the keyboard and keeps an unsaved edit while closed', async ({ page, request }) => {
  const row = await seed(request, 'dashboard-expand');
  await loginUi(page);
  const card = page.getByRole('article', { name: row.title, exact: true });
  const edit = card.getByRole('button', { name: `Edit details for ${row.title}` });
  const title = card.getByRole('textbox', { name: 'Title', exact: true });
  const summary = card.locator('.request-summary');
  await expect(summary).toBeVisible();
  await expect(edit).toBeHidden();
  await summary.press('Enter');
  await edit.click();
  await title.fill('Unsaved title');
  await summary.press('Enter');
  await expect(title).toBeHidden();
  await summary.press('Enter');
  await expect(title).toHaveValue('Unsaved title');
});

test('an unsent comment and edit are still there after a search hides the request', async ({ page, request }) => {
  const row = await seed(request, 'dashboard-unsent');
  await loginUi(page);
  const card = page.getByRole('article', { name: row.title, exact: true });
  const search = page.getByRole('searchbox', { name: 'Search requests' });
  const edit = card.getByRole('button', { name: `Edit details for ${row.title}` });
  const description = card.getByRole('textbox', { name: 'Description', exact: true });
  const comment = card.getByRole('textbox', { name: /^New comment/ });
  await expand(card);
  await edit.click();
  await description.fill('Unsent details');
  await card.getByText('Comments', { exact: true }).click();
  await comment.fill('Unsent comment');

  await search.fill('dashboard-no-match');
  await expect(card).toHaveCount(0);
  await search.fill('');
  await expand(card);
  await card.getByText('Comments', { exact: true }).click();
  await expect(comment).toHaveValue('Unsent comment');
  await edit.click();
  await expect(description).toHaveValue('Unsent details');

  await card.getByRole('button', { name: 'Cancel' }).click();
  await edit.click();
  await expect(description).toHaveValue('Dashboard migration');
});

test('a save during the first history load shows up without refreshing the history', async ({ page, request }) => {
  const row = await seed(request, 'dashboard-history-race');
  await loginUi(page);
  const card = page.getByRole('article', { name: row.title, exact: true });
  const { promise: held, resolve: release } = Promise.withResolvers();
  const { promise: captured, resolve: capture } = Promise.withResolvers();
  await page.route(`**/api/requests/${row.id}/history?*`, async route => {
    const response = await route.fetch();
    capture();
    await held;
    await route.fulfill({ response }).catch(() => {});
  }, { times: 1 });
  await expand(card);
  await card.getByText('Change history', { exact: true }).click();
  await captured;
  await card.getByRole('combobox', { name: `Priority for ${row.title}` }).selectOption('HIGH');
  await card.getByRole('button', { name: `Save priority for ${row.title}` }).click();
  await expect(card.locator('.pill.priority-high')).toBeVisible();
  release();
  const history = card.getByRole('list', { name: `Change history for ${row.title}` });
  await expect(history.getByRole('listitem').first()).toHaveText(/priority.*Medium → High/s);
});

test('an open history shows the entry the escalation job wrote when a refresh finds the request urgent', async ({ page, request }) => {
  const row = await seed(request, 'dashboard-history-urgent');
  await loginUi(page);
  const card = page.getByRole('article', { name: row.title, exact: true });
  const history = card.getByRole('list', { name: `Change history for ${row.title}` });
  await expand(card);
  await card.getByText('Change history', { exact: true }).click();
  await expect(history.getByRole('listitem')).toHaveCount(1);
  // The job needs hours to mark a request urgent, so the refresh and the new entry are stubbed.
  await page.route(`**/api/requests/${row.id}/history?*`, async route => {
    const response = await route.fetch();
    const body = await response.json();
    const entry = { id: 1e9, field: 'URGENT', oldValue: 'No', newValue: 'Yes', changedAt: new Date().toISOString(), actorUsername: 'system' };
    await route.fulfill({ response, json: { ...body, items: [entry, ...body.items] } });
  });
  await listFirst(page, [{ ...row, urgent: true }]);
  await page.getByRole('button', { name: 'Refresh', exact: true }).click();
  await expect(history.getByRole('listitem').first()).toHaveText(/urgent.*No → Yes/s);
});

test('a status save that a refresh loaded first is counted once', async ({ page, request }) => {
  const row = await seed(request, 'dashboard-status-refresh');
  await loginUi(page);
  const card = page.getByRole('article', { name: row.title, exact: true });
  await expand(card);
  await card.getByRole('combobox', { name: `Status for ${row.title}` }).selectOption('IN_PROGRESS');
  const { promise: held, resolve: release } = Promise.withResolvers();
  const { promise: captured, resolve: capture } = Promise.withResolvers();
  await page.route(`**/api/requests/${row.id}/status`, async route => {
    const response = await route.fetch();
    capture();
    await held;
    await route.fulfill({ response }).catch(() => {});
  }, { times: 1 });
  await card.getByRole('button', { name: `Save status for ${row.title}` }).click();
  await captured;
  const refreshed = page.waitForResponse(r => new URL(r.url()).pathname === '/api/requests' && r.request().method() === 'GET');
  await page.getByRole('button', { name: 'Refresh', exact: true }).click();
  const { counts } = await (await refreshed).json();
  await expect(card.locator('.pill.status-in-progress')).toBeVisible();
  release();
  await expect(card.locator(':scope > .notice')).toContainText('Status updated.');
  await expect(page.locator('.stat-new .stat-number')).toHaveText(String(counts.newCount));
  await expect(page.locator('.stat-progress .stat-number')).toHaveText(String(counts.inProgressCount));
});

test('a created request that a refresh loaded first appears once', async ({ page }) => {
  await loginUi(page);
  await expect(page.getByText('Loading requests…', { exact: true })).toHaveCount(0);
  const form = page.getByRole('complementary', { name: 'Create request' });
  await form.getByRole('textbox', { name: /^Title/ }).fill('dashboard-create-refresh');
  await form.getByRole('textbox', { name: /^Description/ }).fill('Created during a refresh');
  const { promise: held, resolve: release } = Promise.withResolvers();
  const { promise: captured, resolve: capture } = Promise.withResolvers();
  await page.route('**/api/requests', async route => {
    if (route.request().method() !== 'POST') return route.continue();
    const response = await route.fetch();
    capture();
    await held;
    await route.fulfill({ response }).catch(() => {});
  });
  await form.getByRole('button', { name: 'Create request', exact: true }).click();
  await captured;
  const refreshed = page.waitForResponse(r => new URL(r.url()).pathname === '/api/requests' && r.request().method() === 'GET');
  await page.getByRole('button', { name: 'Refresh', exact: true }).click();
  const { counts } = await (await refreshed).json();
  const card = page.getByRole('article', { name: 'dashboard-create-refresh', exact: true });
  await expect(card).toHaveCount(1);
  release();
  await expect(page.locator('#create-notice')).toContainText('Request created successfully.');
  await expect(card).toHaveCount(1);
  await expect(page.locator('.stat-total .stat-number')).toHaveText(String(counts.total));
});

test('request validation, forbidden and not-found errors retain drafts for manual retry', async ({ page, request }) => {
  const row = await seed(request, 'dashboard-errors');
  await loginUi(page);
  const card = page.getByRole('article', { name: row.title, exact: true });
  await expand(card);
  await card.getByRole('button', { name: `Edit details for ${row.title}` }).click();
  const title = card.getByRole('textbox', { name: 'Title', exact: true });
  await title.fill('   ');
  await card.getByRole('button', { name: 'Save changes' }).click();
  await expect(card.locator(':scope > .notice')).toContainText('Enter both');
  await title.fill('dashboard-errors saved');
  for (const status of [403, 404]) {
    await page.route(`**/api/requests/${row.id}`, route =>
      route.fulfill({ status, json: { detail: status === 403 ? 'Access denied' : 'Request not found' } }));
    await card.getByRole('button', { name: 'Save changes' }).click();
    await expect(card.locator(':scope > .notice')).toContainText(status === 403 ? 'Access denied' : 'Request not found');
    await expect(title).toHaveValue('dashboard-errors saved');
    await expect(card.getByRole('button', { name: 'Save changes' })).toBeFocused();
    await page.unroute(`**/api/requests/${row.id}`);
  }
  await card.getByRole('button', { name: 'Save changes' }).click();
  await expect(page.getByRole('article', { name: 'dashboard-errors saved', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Edit details for dashboard-errors saved' })).toBeFocused();
});

test('late queue responses cannot restore protected content after session loss', async ({ page, request }) => {
  const row = await seed(request, 'dashboard-private-late');
  let staffReads = 0;
  page.on('request', request => {
    if (new URL(request.url()).pathname === '/api/staff') staffReads++;
  });
  const initialStaff = page.waitForResponse(response => new URL(response.url()).pathname === '/api/staff' && response.status() === 200);
  await loginUi(page);
  await initialStaff;
  await expect(page.getByRole('article', { name: row.title, exact: true }).first()).toBeVisible();
  await page.getByText('Manage support staff', { exact: true }).click();
  const refreshStaff = page.getByRole('button', { name: 'Refresh staff' });
  await expect(refreshStaff).toBeEnabled();
  const { promise: held, resolve: release } = Promise.withResolvers();
  const { promise: captured, resolve: capture } = Promise.withResolvers();
  const { promise: finished, resolve: finish } = Promise.withResolvers();
  await page.route('**/api/requests?*', async route => {
    const response = await route.fetch();
    expect(response.status()).toBe(200);
    expect((await response.json()).items.some(item => item.id === row.id)).toBe(true);
    capture();
    await held;
    await route.fulfill({ response }).catch(() => {});
    finish();
  });
  try {
    await page.getByRole('button', { name: 'Refresh', exact: true }).click();
    await captured;
    expect((await page.request.post('/api/session/logout', { headers: await csrfHeaders(page.request) })).status()).toBe(204);
    const denied = page.waitForResponse(response => new URL(response.url()).pathname === '/api/staff' && response.status() === 401);
    await refreshStaff.click();
    await denied;
    await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible();
    await expect(page.getByRole('article')).toHaveCount(0);
    await expect(page.locator('#staff-directory')).toHaveCount(0);
    release();
    await finished;
    await expect(page.getByRole('article')).toHaveCount(0);
    await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible();
    expect(staffReads).toBe(2);
  } finally {
    release();
    await page.unrouteAll({ behavior: 'wait' });
  }
});

test('dashboard desktop and narrow layouts retain labels and keyboard focus', async ({ page, request }) => {
  const row = await seed(request, 'dashboard-layout');
  const person = await (await request.post('/api/staff',
    { headers: await csrfHeaders(request), data: { name: 'dashboard-layout staff' } })).json();
  await loginUi(page);
  await page.getByRole('searchbox', { name: 'Search requests' }).fill(row.title);
  const card = page.getByRole('article', { name: row.title, exact: true });
  await expect(card).toBeVisible();
  await expect(card).toContainText('Requested by e2e-support');
  await expand(card);
  await card.getByRole('button', { name: `Edit details for ${row.title}` }).click();
  await expect(card.getByRole('textbox', { name: 'Title', exact: true })).toBeFocused();
  await card.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(card.getByRole('button', { name: `Edit details for ${row.title}` })).toBeFocused();
  const priority = card.getByRole('combobox', { name: `Priority for ${row.title}` });
  const savePriority = card.getByRole('button', { name: `Save priority for ${row.title}` });
  await priority.selectOption('LOW');
  await savePriority.focus();
  await page.keyboard.press('Enter');
  await expect(card.locator('.pill.priority-low')).toBeVisible();
  await expect(priority).toBeFocused();
  await page.route(`**/api/requests/${row.id}/priority`, route => route.fulfill({ status: 500, json: { detail: 'Priority save failed' } }));
  await priority.selectOption('HIGH');
  await savePriority.focus();
  await page.keyboard.press('Enter');
  await expect(card.locator(':scope > .notice')).toContainText('Priority save failed');
  await expect(savePriority).toBeFocused();
  const assignee = card.getByRole('combobox', { name: `Assigned staff for ${row.title}` });
  const saveAssignment = card.getByRole('button', { name: 'Save assignment' });
  await assignee.selectOption(person.id);
  await saveAssignment.focus();
  await page.keyboard.press('Enter');
  await expect(card).toContainText(`Assigned staff: ${person.name}`);
  await expect(saveAssignment).toBeDisabled();
  await expect(assignee).toBeFocused();
  await page.route(`**/api/requests/${row.id}/assignment`,
    route => route.fulfill({ status: 500, json: { detail: 'Assignment save failed' } }));
  await assignee.selectOption('');
  await saveAssignment.focus();
  await page.keyboard.press('Enter');
  await expect(card.locator(':scope > .notice')).toContainText('Assignment save failed');
  await expect(saveAssignment).toBeFocused();
  for (const [width, height, name] of [[1440, 1000, 'desktop'], [390, 844, 'narrow']]) {
    await page.setViewportSize({ width, height });
    await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    await page.screenshot({ path: `/results/dashboard-${name}.png`, fullPage: true });
  }
  const newTitle = page.getByRole('complementary', { name: 'Create request' }).getByRole('textbox', { name: /^Title/ });
  await expect(newTitle).toBeHidden();
  await page.getByRole('button', { name: 'New request' }).focus();
  await page.keyboard.press('Enter');
  await page.keyboard.press('Tab');
  await expect(newTitle).toBeFocused();
  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible();
  await page.getByRole('textbox', { name: 'Username', exact: true }).focus();
  await page.keyboard.press('Tab');
  await expect(page.getByLabel('Password', { exact: true })).toBeFocused();
  await page.screenshot({ path: '/results/login-narrow.png', fullPage: true });
});

test('request creation failures keep input and the created request appears once retried', async ({ page }) => {
  await loginUi(page);
  await page.getByRole('searchbox', { name: 'Search requests' }).fill('dashboard-status');
  const form = page.getByRole('complementary', { name: 'Create request' });
  const title = form.getByRole('textbox', { name: /^Title/ });
  await title.fill('dashboard-status created');
  await form.getByRole('textbox', { name: /^Description/ }).fill('Retained on failure');
  let calls = 0;
  const { promise: held, resolve: release } = Promise.withResolvers();
  await page.route('**/api/requests', async route => {
    if (route.request().method() === 'POST') {
      calls++;
      await held;
      return route.fulfill({ status: 503, json: { detail: 'Creation unavailable' } });
    }
    return route.continue();
  });
  const pending = page.waitForRequest(r => new URL(r.url()).pathname === '/api/requests' && r.method() === 'POST');
  try {
    await form.getByRole('button', { name: 'Create request', exact: true }).click();
    await pending;
    await title.press('End');
    await title.press('X');
    await expect(title).toHaveValue('dashboard-status created');
  } finally {
    release();
  }
  await expect(page.locator('#create-notice')).toContainText('Creation unavailable');
  await expect(title).toHaveValue('dashboard-status created');
  expect(calls).toBe(1);
  await page.unroute('**/api/requests');
  await form.getByRole('button', { name: 'Create request', exact: true }).click();
  await expect(page.getByRole('article', { name: 'dashboard-status created', exact: true })).toBeVisible();
});

test('assignment filters retain known staff beyond the first directory page', async ({ page, request }) => {
  const row = await seed(request, 'dashboard-known-staff');
  const people = [];
  for (let i = 0; i < 28; i++) {
    const response = await request.post('/api/staff', { headers: await csrfHeaders(request), data: { name: `Known staff ${i}` } });
    expect(response.status()).toBe(201);
    people.push(await response.json());
  }
  const first = await (await request.get('/api/staff?limit=25')).json();
  const person = people.find(p => !first.items.some(item => item.id === p.id));
  expect(person).toBeTruthy();
  expect((await request.patch(`/api/requests/${row.id}/assignment`,
    { headers: await csrfHeaders(request), data: { staffId: person.id } })).status()).toBe(200);
  await loginUi(page);
  await page.getByRole('searchbox', { name: 'Search requests' }).fill(row.title);
  const card = page.getByRole('article', { name: row.title, exact: true });
  await expand(card);
  await card.getByRole('combobox', { name: `Assigned staff for ${row.title}` }).selectOption('');
  await card.getByRole('button', { name: 'Save assignment' }).click();
  await expect(card).toContainText('Assigned staff: Unassigned');
  await page.getByRole('combobox', { name: 'Filter by assigned staff' }).selectOption(person.id);
  await expect(card).toHaveCount(0);
});

// The backend only marks a request urgent hours after it was created, so the tests add these rows to the
// top of the real queue pages, where the server would list them.
async function listFirst(page, rows) {
  await page.route('**/api/requests?*', async route => {
    if (new URL(route.request().url()).searchParams.has('urgent')) return route.continue();
    const response = await route.fetch();
    const queue = await response.json();
    const others = queue.items.filter(item => !rows.some(row => row.id === item.id));
    await route.fulfill({ response, json: { ...queue, items: [...rows, ...others] } });
  });
}

test('a waiting request shows its respond-by time and urgency until support answers', async ({ page, request }) => {
  await loginApi(request, 'REQUESTER');
  const token = 'dashboard-respond-by';
  const rows = [];
  for (const name of ['comment', 'priority', 'status', 'no response times']) {
    rows.push(await api(request, 'POST', '/api/requests', { title: `${token} ${name}`, description: 'Waiting' }));
  }
  const [commented, raised, started, older] = rows.map(row => page.getByRole('article', { name: row.title, exact: true }));
  const urgent = card => card.getByText('Urgent', { exact: true });
  const respondBy = card => card.getByText(/^Respond by /);
  const comment = async body => {
    await commented.getByRole('textbox', { name: 'New comment' }).fill(body);
    await commented.getByRole('button', { name: 'Add comment' }).click();
    await expect(commented.getByRole('listitem').filter({ hasText: body })).toBeVisible();
  };
  // The last one is how a backend from before response times sends a request, which happens during a rollout.
  await listFirst(page, [...rows.slice(0, 2).map(row => ({ ...row, urgent: true })),
    { ...rows[2], urgent: true, respondBy: '2020-01-01T00:00:00Z' },
    { ...rows[3], respondBy: undefined, firstResponseAt: undefined, urgent: undefined }]);

  await loginUi(page, 'REQUESTER');
  await expect(page.getByRole('combobox', { name: 'Filter by urgency' })).toHaveCount(0);
  await expand(commented);
  await commented.getByText('Comments', { exact: true }).click();
  await comment('Any news?');
  await expect(urgent(commented)).toBeVisible();
  await expect(respondBy(commented)).toBeVisible();
  await expect(older).toBeVisible();
  await expect(respondBy(older)).toHaveCount(0);
  await expect(started.getByText(/^Response was due /)).toBeVisible();
  await page.getByRole('button', { name: 'Sign out' }).click();

  await loginUi(page);
  await expand(commented);
  await commented.getByText('Comments', { exact: true }).click();
  await comment('Looking into it');
  await expect(urgent(commented)).toHaveCount(0);
  await expect(respondBy(commented)).toHaveCount(0);

  const before = await respondBy(raised).textContent();
  await expand(raised);
  await raised.getByRole('combobox', { name: /^Priority for / }).selectOption('HIGH');
  await raised.getByRole('button', { name: /^Save priority for / }).click();
  await expect(urgent(raised)).toHaveCount(0);
  await expect(respondBy(raised)).not.toHaveText(before);

  await expand(started);
  await started.getByRole('combobox', { name: /^Status for / }).selectOption('IN_PROGRESS');
  await started.getByRole('button', { name: /^Save status for / }).click();
  await expect(urgent(started)).toHaveCount(0);
  await expect(respondBy(started)).toHaveCount(0);
});

test('a new request goes below urgent ones, and support can list only urgent ones', async ({ page, request }) => {
  const token = 'dashboard-urgent-order';
  const row = await seed(request, `${token} waiting`);
  await listFirst(page, [{ ...row, urgent: true }]);
  await loginUi(page);
  const titles = page.getByRole('region', { name: 'Request queue' }).getByRole('heading', { level: 3 });
  await expect(titles.first()).toHaveText(row.title);
  await createRequest(page, `${token} second`);
  await expect(titles.nth(0)).toHaveText(row.title);
  await expect(titles.nth(1)).toHaveText(`${token} second`);

  // No request in this stack is old enough to be urgent, so the server's urgent list is empty.
  await page.getByRole('combobox', { name: 'Filter by urgency' }).selectOption({ label: 'Urgent only' });
  await expect(page.getByText('0 matching requests loaded')).toBeVisible();
  await createRequest(page, `${token} third`);
  await expect(page.getByText('0 matching requests loaded')).toBeVisible();
  await expect(page.getByRole('article', { name: `${token} third` })).toHaveCount(0);
});

test('the queue picks up new requests by itself, but waits while a card is open', async ({ page, request }) => {
  const token = 'dashboard-auto-refresh';
  await page.clock.install();
  await loginUi(page);
  await page.getByRole('searchbox', { name: 'Search requests' }).fill(token);
  await expect(page.getByText('0 matching requests loaded')).toBeVisible();
  await seed(request, `${token} first`);
  await page.clock.runFor(35_000);
  const first = page.getByRole('article', { name: `${token} first`, exact: true });
  await expect(first).toBeVisible();

  await expand(first);
  await seed(request, `${token} second`);
  let asked = 0;
  page.on('request', sent => { if (new URL(sent.url()).pathname === '/api/requests') asked++; });
  await page.clock.runFor(35_000);
  expect(asked).toBe(0);
  await expand(first);
  await page.clock.runFor(5_000);
  await expect(page.getByRole('article', { name: `${token} second`, exact: true })).toBeVisible();
});

test('Load more shows a request that turned urgent after the first page', async ({ page, request }) => {
  const token = 'dashboard-turned-urgent';
  const first = await seed(request, `${token} first`);
  const later = await seed(request, `${token} later`);
  const turned = { ...await seed(request, `${token} turned`), urgent: true };
  // The job can't be made to run here, so the pages are stubbed.
  await page.route('**/api/requests?*', async route => {
    const query = new URL(route.request().url()).searchParams;
    const items = query.has('urgent') ? [turned] : query.has('cursor') ? [later] : [first];
    const response = await route.fetch({ url: route.request().url().replace(/[?&]cursor=[^&]*/, '') });
    await route.fulfill({ response, json: { ...await response.json(), items, nextCursor: query.has('cursor') ? null : 'more' } });
  });
  await loginUi(page);
  const titles = page.getByRole('region', { name: 'Request queue' }).getByRole('heading', { level: 3 });
  await expect(titles).toHaveText([first.title]);

  await page.getByRole('button', { name: 'Load more requests' }).click();

  await expect(titles).toHaveText([turned.title, first.title, later.title]);
});

test('a new request is not placed above urgent ones still to load, and a new filter holds Load more', async ({ page, request }) => {
  const token = 'dashboard-urgent-pages';
  const urgent = { ...await seed(request, `${token} urgent`), urgent: true };
  const waiting = await seed(request, `${token} waiting`);
  let loaded = { items: [urgent], nextCursor: null };
  await page.route('**/api/requests?*', async route => {
    const response = await route.fetch();
    await route.fulfill({ response, json: { ...await response.json(), ...loaded } });
  });
  await loginUi(page);
  const titles = page.getByRole('region', { name: 'Request queue' }).getByRole('heading', { level: 3 });
  const refresh = page.getByRole('button', { name: 'Refresh', exact: true });
  await expect(titles).toHaveText([urgent.title]);
  await createRequest(page, `${token} first`);
  await expect(titles).toHaveText([urgent.title, `${token} first`]);

  // More to load after a page of urgent requests only, so there can be urgent ones still to come.
  loaded = { items: [urgent], nextCursor: 'more' };
  await refresh.click();
  await expect(titles).toHaveText([urgent.title]);
  await createRequest(page, `${token} second`);
  await expect(titles).toHaveText([urgent.title]);

  loaded = { items: [urgent, waiting], nextCursor: 'more' };
  await refresh.click();
  await expect(titles).toHaveText([urgent.title, waiting.title]);
  await createRequest(page, `${token} third`);
  await expect(titles).toHaveText([urgent.title, `${token} third`, waiting.title]);

  // With the clock paused the urgent list is never asked for, so the cursor is still the other list's.
  const more = page.getByRole('button', { name: 'Load more requests' });
  await expect(more).toBeEnabled();
  await page.clock.install();
  await page.clock.pauseAt(Date.now() + 60_000);
  await page.getByRole('combobox', { name: 'Filter by urgency' }).selectOption('urgent');
  await expect(more).toBeDisabled();
});

test('a save on a tall card keeps its message in view, even after a failed refresh', async ({ page, request }) => {
  await page.setViewportSize({ width: 390, height: 720 });
  await loginApi(request);
  // Long enough that the top of the card is off screen when Save priority is pressed.
  const row = await api(request, 'POST', '/api/requests',
    { title: 'dashboard-tall card', description: 'Paper is stuck. '.repeat(120) });
  await loginUi(page);
  const card = page.getByRole('article', { name: row.title, exact: true });
  await expand(card);
  await page.route('**/api/requests?*', route => route.fulfill({ status: 503, json: { detail: 'Queue unavailable' } }));
  await page.getByRole('button', { name: 'Refresh', exact: true }).click();
  await expect(page.getByText('Could not load requests: Queue unavailable')).toBeVisible();

  await card.getByRole('combobox', { name: `Priority for ${row.title}` }).selectOption('HIGH');
  await card.getByRole('button', { name: `Save priority for ${row.title}` }).click();
  await expect(card.locator(':scope > .notice')).toContainText('Priority updated.');
  await expect(card.locator(':scope > .notice')).toBeInViewport();
});
