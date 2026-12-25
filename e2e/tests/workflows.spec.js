import { test, expect } from '@playwright/test';
import {
  api, createRequest, expand, holdResponse, loginApi, loginUi, mutate, requestCard as card, requestTitles as titles,
} from './auth.js';

const cards = page => page.getByRole('region', { name: 'Request queue' }).getByRole('article');
const historyValues = history => history.getByRole('listitem').getByRole('paragraph');

function queueResponse(page, parameters) {
  return page.waitForResponse(response => {
    const url = new URL(response.url());
    return url.pathname === '/api/requests' && response.request().method() === 'GET'
      && !url.searchParams.has('cursor')
      && Object.entries(parameters).every(([key, value]) => url.searchParams.get(key) === value);
  });
}

async function search(page, query) {
  const [response] = await Promise.all([
    queueResponse(page, { q: query }),
    page.getByRole('searchbox', { name: 'Search requests' }).fill(query),
  ]);
  expect(response.status()).toBe(200);
}

async function filter(page, value) {
  const [response] = await Promise.all([
    queueResponse(page, { staffId: value && value !== 'unassigned' ? value : null,
      unassigned: value === 'unassigned' ? 'true' : null }),
    page.getByRole('combobox', { name: 'Filter by assigned staff' }).selectOption(value),
  ]);
  expect(response.status()).toBe(200);
}

async function create(page, title, description = 'Initial details') {
  const created = await createRequest(page, title, description);
  await expect(card(page, title)).toContainText(description);
  return created;
}

test.beforeEach(async ({ page, request }) => {
  await loginApi(request);
  await loginUi(page);
});

test('create and edit a request, then reload its saved details', async ({ page, request }) => {
  await search(page, 'e2e-create');
  const created = await create(page, 'e2e-create initial', 'Original description');
  const original = card(page, created.title);
  await expand(original);
  await original.getByRole('button', { name: `Edit details for ${created.title}` }).click();
  await original.getByRole('textbox', { name: 'Title', exact: true }).fill('e2e-create edited');
  await original.getByRole('textbox', { name: 'Description', exact: true }).fill('Saved description');
  await mutate(page, 'PUT', `/api/requests/${created.id}`,
    () => original.getByRole('button', { name: 'Save changes' }).click());
  await expect(card(page, created.title)).toHaveCount(0);
  await expect(card(page, 'e2e-create edited')).toContainText('Saved description');

  await page.reload();
  await search(page, 'e2e-create');
  await expect(titles(page)).toHaveText(['e2e-create edited']);
  await expect(card(page, 'e2e-create edited')).toContainText('Saved description');
  expect(await api(request, 'GET', `/api/requests/${created.id}`)).toMatchObject({
    id: created.id, title: 'e2e-create edited', description: 'Saved description',
  });
});

test('create staff, assign and unassign requests, and filter the queue', async ({ page, request }) => {
  await search(page, 'e2e-assignment');
  const assigned = await create(page, 'e2e-assignment allocated');
  const waiting = await create(page, 'e2e-assignment waiting');
  await page.getByText('Manage support staff', { exact: true }).click();
  await page.getByRole('textbox', { name: 'Staff name' }).fill('E2E assignment staff');
  const person = await mutate(page, 'POST', '/api/staff',
    () => page.getByRole('button', { name: 'Create staff', exact: true }).click());
  expect(person).toMatchObject({ name: 'E2E assignment staff', active: true });
  const assignedCard = card(page, assigned.title);
  await expand(assignedCard);
  await assignedCard.getByRole('combobox', { name: `Assigned staff for ${assigned.title}` }).selectOption(person.id);
  await mutate(page, 'PATCH', `/api/requests/${assigned.id}/assignment`,
    () => assignedCard.getByRole('button', { name: 'Save assignment' }).click());

  await page.reload();
  await search(page, 'e2e-assignment');
  await expand(assignedCard);
  await expect(assignedCard.getByRole('combobox', { name: `Assigned staff for ${assigned.title}` })).toHaveValue(person.id);
  expect(await api(request, 'GET', `/api/requests/${assigned.id}`)).toMatchObject({
    assigneeId: person.id, assignee: person.name,
  });
  await filter(page, person.id);
  await expect(titles(page)).toHaveText([assigned.title]);
  await filter(page, 'unassigned');
  await expect(titles(page)).toHaveText([waiting.title]);

  await filter(page, '');
  await expand(assignedCard);
  await assignedCard.getByRole('combobox', { name: `Assigned staff for ${assigned.title}` }).selectOption('');
  await mutate(page, 'PATCH', `/api/requests/${assigned.id}/assignment`,
    () => assignedCard.getByRole('button', { name: 'Save assignment' }).click());
  await filter(page, person.id);
  await expect(cards(page)).toHaveCount(0);
  await filter(page, 'unassigned');
  await expect(titles(page)).toHaveText([waiting.title, assigned.title]);
});

test('a save over a change by someone else is refused once and shows that change', async ({ page, request }) => {
  const first = await api(request, 'POST', '/api/staff', { name: 'E2E conflict first' });
  const second = await api(request, 'POST', '/api/staff', { name: 'E2E conflict second' });
  const created = await api(request, 'POST', '/api/requests', { title: 'e2e-conflict request', description: 'Initial details' });
  const path = `/api/requests/${created.id}`;
  await api(request, 'PATCH', `${path}/assignment`, { staffId: first.id });
  await search(page, created.title);
  const item = card(page, created.title);
  await expand(item);
  await api(request, 'PATCH', `${path}/priority`, { priority: 'HIGH' });
  await api(request, 'PATCH', `${path}/assignment`, { staffId: second.id });

  await item.getByRole('combobox', { name: `Priority for ${created.title}` }).selectOption('LOW');
  const savePriority = item.getByRole('button', { name: `Save priority for ${created.title}` });
  await savePriority.click();
  await expect(item.locator(':scope > .notice')).toContainText('The priority was changed in the meantime');
  await expect(item.locator('.pill.priority-high')).toBeVisible();
  await savePriority.click();
  await expect(item.locator('.pill.priority-low')).toBeVisible();

  await api(request, 'PATCH', `${path}/assignment`, { staffId: first.id });
  await item.getByRole('combobox', { name: `Assigned staff for ${created.title}` }).selectOption('');
  const saveAssignment = item.getByRole('button', { name: 'Save assignment' });
  await saveAssignment.click();
  await expect(item.locator(':scope > .notice')).toContainText('The assignment was changed in the meantime');
  await expect(item).toContainText('Assigned staff: E2E conflict first');
  await saveAssignment.click();
  await expect(item).toContainText('Assigned staff: Unassigned');
});

test('status and priority changes persist with before/after history', async ({ page, request }) => {
  await search(page, 'e2e-history');
  const created = await create(page, 'e2e-history changes');
  const item = card(page, created.title);
  await expand(item);
  await item.getByText('Change history', { exact: true }).click();
  const openHistory = item.getByRole('list', { name: `Change history for ${created.title}` });
  await expect(openHistory.getByRole('listitem')).toHaveCount(1);
  await item.getByRole('combobox', { name: `Priority for ${created.title}` }).selectOption('HIGH');
  await mutate(page, 'PATCH', `/api/requests/${created.id}/priority`,
    () => item.getByRole('button', { name: `Save priority for ${created.title}` }).click());
  await expect(openHistory.getByRole('listitem').first()).toHaveText(/priority.*Medium → High/s);
  await expect(item.getByRole('combobox', { name: `Priority for ${created.title}` })).toHaveValue('HIGH');
  await item.getByRole('combobox', { name: `Priority for ${created.title}` }).selectOption('LOW');
  await item.getByRole('combobox', { name: `Status for ${created.title}` }).selectOption('IN_PROGRESS');
  await expect(item.getByRole('button', { name: `Save status for ${created.title}` })).toBeVisible();
  await page.reload();
  await search(page, 'e2e-history');
  await expand(item);
  await expect(item.getByRole('combobox', { name: `Status for ${created.title}` })).toHaveValue('NEW');
  await expect(item.getByRole('button', { name: `Save status for ${created.title}` })).toHaveCount(0);
  expect(await api(request, 'GET', `/api/requests/${created.id}`)).toMatchObject({ status: 'NEW', priority: 'HIGH' });
  for (const status of ['IN_PROGRESS', 'RESOLVED']) {
    await item.getByRole('combobox', { name: `Status for ${created.title}` }).selectOption(status);
    await mutate(page, 'PATCH', `/api/requests/${created.id}/status`,
      () => item.getByRole('button', { name: `Save status for ${created.title}` }).click());
    await expect(item.getByRole('combobox', { name: `Status for ${created.title}` })).toHaveValue(status);
    await expect(status === 'IN_PROGRESS'
      ? item.getByRole('combobox', { name: `Status for ${created.title}` })
      : item.getByRole('button', { name: `Edit details for ${created.title}` })).toBeFocused();
  }
  await page.reload();
  await search(page, 'e2e-history');
  await expand(item);
  await expect(item.getByRole('combobox', { name: `Status for ${created.title}` })).toBeDisabled();
  await expect(item.getByRole('combobox', { name: `Priority for ${created.title}` })).toHaveValue('HIGH');
  await item.getByText('Change history', { exact: true }).click();
  const history = item.getByRole('list', { name: `Change history for ${created.title}` });
  await expect(history.getByRole('listitem')).toHaveText([
    /status.*In progress → Resolved/s,
    /status.*New → In progress/s,
    /priority.*Medium → High/s,
    /created.*Created: e2e-history changes/s,
  ]);
  expect(await api(request, 'GET', `/api/requests/${created.id}`)).toMatchObject({
    status: 'RESOLVED', priority: 'HIGH',
  });
});

test('a comment added from the card is listed with its author and kept after a reload', async ({ page }) => {
  await search(page, 'e2e-comment');
  const created = await create(page, 'e2e-comment thread');
  const item = card(page, created.title);
  await expand(item);
  await item.getByText('Comments', { exact: true }).click();
  const comments = item.getByRole('list', { name: `Comments on ${created.title}` });
  await expect(item.getByText('No comments yet.')).toBeVisible();
  await item.getByRole('textbox', { name: 'New comment' }).fill('Called the requester back');
  await mutate(page, 'POST', `/api/requests/${created.id}/comments`,
    () => item.getByRole('button', { name: 'Add comment' }).click());
  await expect(comments.getByRole('listitem')).toHaveText(/e2e-support.*Called the requester back/s);
  await expect(item.getByRole('textbox', { name: 'New comment' })).toBeFocused();
  await expect(item.getByRole('textbox', { name: 'New comment' })).toHaveValue('');
  await page.reload();
  await search(page, 'e2e-comment');
  await expand(item);
  await item.getByText('Comments', { exact: true }).click();
  await expect(comments.getByRole('listitem')).toHaveText(/Called the requester back/);
});

test('refreshing comments shows new replies and keeps a comment posted during the refresh', async ({ page, request }) => {
  const created = await api(request, 'POST', '/api/requests',
    { title: 'e2e-comment-refresh thread', description: 'Initial details' });
  const path = `/api/requests/${created.id}/comments`;
  // Answered before the page loads it, because the first answer from a card loads its comments again.
  await api(request, 'POST', path, { body: 'Initial comment' });
  let loads = 0;
  page.on('request', sent => {
    if (sent.method() === 'GET' && new URL(sent.url()).pathname === path) loads++;
  });
  await search(page, 'e2e-comment-refresh');
  const item = card(page, created.title);
  await expand(item);
  await item.getByText('Comments', { exact: true }).click();
  const comments = item.getByRole('list', { name: `Comments on ${created.title}` })
    .getByRole('listitem').getByRole('paragraph');
  await expect(comments).toHaveText(['Initial comment']);

  await api(request, 'POST', path, { body: 'Posted from a different session' });
  const refresh = await holdResponse(page, `**${path}?*`, { times: 1 });
  try {
    await item.getByRole('button', { name: 'Refresh comments' }).click();
    await refresh.answered;
    await item.getByRole('textbox', { name: 'New comment' }).fill('Posted during refresh');
    await mutate(page, 'POST', path, () => item.getByRole('button', { name: 'Add comment' }).click());
  } finally {
    refresh.release();
  }
  await expect(comments).toHaveText([
    'Posted during refresh', 'Posted from a different session', 'Initial comment',
  ]);
  expect(loads).toBe(2);
});

test('new comments and changes show up on reopening the list or the card and on Refresh', async ({ page, request }) => {
  await search(page, 'e2e-entries');
  const created = await create(page, 'e2e-entries thread');
  const item = card(page, created.title);
  const path = `/api/requests/${created.id}`;
  const comments = item.getByRole('list', { name: `Comments on ${created.title}` });
  await expand(item);
  await item.getByText('Change history', { exact: true }).click();
  await item.getByText('Comments', { exact: true }).click();
  await expect(item.getByText('No comments yet.')).toBeVisible();

  await item.getByText('Comments', { exact: true }).click();
  await api(request, 'POST', `${path}/comments`, { body: 'Posted while the list was closed' });
  await item.getByText('Comments', { exact: true }).click();
  await expect(comments).toContainText('Posted while the list was closed');

  await expand(item);
  await api(request, 'POST', `${path}/comments`, { body: 'Posted while the card was closed' });
  await api(request, 'PATCH', `${path}/priority`, { priority: 'HIGH' });
  await expand(item);
  await expect(comments).toContainText('Posted while the card was closed');
  await expect(item.getByRole('list', { name: `Change history for ${created.title}` })).toContainText('Medium → High');

  await api(request, 'POST', `${path}/comments`, { body: 'Posted before Refresh' });
  await page.getByRole('button', { name: 'Refresh', exact: true }).click();
  await expect(comments).toContainText('Posted before Refresh');
});

test('older comments stay on screen when a save loads the list again', async ({ page, request }) => {
  const created = await api(request, 'POST', '/api/requests',
    { title: 'e2e-older-comments thread', description: 'Long thread' });
  const path = `/api/requests/${created.id}/comments`;
  const post = async count => {
    for (let i = 1; i <= count; i++) await api(request, 'POST', path, { body: `Comment ${i}` });
  };
  await post(30);
  await search(page, 'e2e-older-comments');
  const item = card(page, created.title);
  await expand(item);
  await item.getByText('Comments', { exact: true }).click();
  const comments = item.getByRole('list', { name: `Comments on ${created.title}` }).getByRole('listitem');
  await expect(comments).toHaveCount(25);

  const loadOlder = item.getByRole('button', { name: 'Load older comments' });
  const saveReloads = async (priority, saved = () => {}) => {
    await item.getByRole('combobox', { name: `Priority for ${created.title}` }).selectOption(priority);
    const reloaded = page.waitForResponse(r => new URL(r.url()).pathname === path && !r.url().includes('cursor='));
    await mutate(page, 'PATCH', `/api/requests/${created.id}/priority`,
      () => item.getByRole('button', { name: `Save priority for ${created.title}` }).click());
    saved();
    await (await reloaded).finished();
    await expect(item.getByText('Loading comments…')).toBeHidden();
  };
  // Saved while the older ones load, so the reload waits for them.
  const older = await holdResponse(page, `**${path}?*cursor=*`, { times: 1 });
  await loadOlder.click();
  await older.answered;
  await saveReloads('HIGH', older.release);
  await expect(comments).toHaveCount(30);
  await expect(loadOlder).toBeHidden();

  // One more than a page, so the newest page no longer reaches the ones on screen.
  await post(26);
  await saveReloads('LOW');
  await expect(comments).toHaveCount(25);
  await expect(loadOlder).toBeVisible();
});

test('a comment whose save returns late is listed below a newer comment loaded by a refresh', async ({ page, request }) => {
  const created = await api(request, 'POST', '/api/requests',
    { title: 'e2e-comment-late thread', description: 'Initial details' });
  const path = `/api/requests/${created.id}/comments`;
  // Answered before the page loads it, for the same reason as above.
  await api(request, 'PATCH', `/api/requests/${created.id}/status`, { status: 'IN_PROGRESS' });
  await search(page, 'e2e-comment-late');
  const item = card(page, created.title);
  await expand(item);
  await item.getByText('Comments', { exact: true }).click();
  const comments = item.getByRole('list', { name: `Comments on ${created.title}` })
    .getByRole('listitem').getByRole('paragraph');
  await expect(item.getByText('No comments yet.')).toBeVisible();

  const save = await holdResponse(page, `**${path}`);
  try {
    await item.getByRole('textbox', { name: 'New comment' }).fill('Posted first');
    await item.getByRole('button', { name: 'Add comment' }).click();
    await save.answered;
    await api(request, 'POST', path, { body: 'Posted second from a different session' });
    await item.getByRole('button', { name: 'Refresh comments' }).click();
    await expect(comments).toHaveText(['Posted second from a different session', 'Posted first']);
  } finally {
    save.release();
  }
  await expect(item.getByRole('textbox', { name: 'New comment' })).toHaveValue('');
  await expect(comments).toHaveText(['Posted second from a different session', 'Posted first']);
});

test('search and staff filters paginate queue and history without shifts or duplicates', async ({ page, request }) => {
  const person = await api(request, 'POST', '/api/staff', { name: 'E2E pages primary' });
  const other = await api(request, 'POST', '/api/staff', { name: 'E2E pages other' });
  const matching = [];
  for (let index = 0; index < 31; index++) {
    const row = await api(request, 'POST', '/api/requests', {
      title: `e2e-pages-match ${String(index).padStart(2, '0')}`, description: 'Initial details',
    });
    await api(request, 'PATCH', `/api/requests/${row.id}/assignment`, { staffId: person.id });
    matching.push(row);
  }
  for (const [title, staffId] of [['e2e-pages-match other', other.id],
    ['e2e-pages-match unassigned', null], ['e2e-pages-unrelated', person.id]]) {
    const row = await api(request, 'POST', '/api/requests', { title, description: 'Filter decoy' });
    if (staffId) await api(request, 'PATCH', `/api/requests/${row.id}/assignment`, { staffId });
  }
  const oldest = matching[0];
  for (let index = 1; index <= 26; index++) {
    await api(request, 'PUT', `/api/requests/${oldest.id}`, {
      title: oldest.title, description: `Saved revision ${String(index).padStart(2, '0')}`,
    });
  }
  await page.reload();
  await page.getByText('Manage support staff', { exact: true }).click();
  await page.getByRole('searchbox', { name: 'Search staff' }).fill('E2E pages');
  await expect(page.getByRole('combobox', { name: 'Filter by assigned staff' })
    .locator('option', { hasText: other.name })).toHaveCount(1);
  await search(page, 'e2e-pages-match');
  await filter(page, person.id);
  const expectedTitles = matching.map(row => row.title).reverse();
  await expect(titles(page)).toHaveText(expectedTitles.slice(0, 25));

  const arrival = await api(request, 'POST', '/api/requests', {
    title: 'e2e-pages-match new arrival', description: 'Arrived after page one',
  });
  await api(request, 'PATCH', `/api/requests/${arrival.id}/assignment`, { staffId: person.id });
  await page.getByRole('button', { name: 'Load more requests' }).click();
  await expect(titles(page)).toHaveText(expectedTitles);
  expect(new Set(await titles(page).allTextContents()).size).toBe(31);
  await expect(page.getByRole('button', { name: 'Load more requests' })).toBeHidden();
  await page.getByRole('button', { name: 'Refresh', exact: true }).click();
  await expect(titles(page)).toHaveText([arrival.title, ...expectedTitles].slice(0, 25));
  await search(page, oldest.title);
  await expect(titles(page)).toHaveText([oldest.title]);

  const before = await api(request, 'GET', `/api/requests/${oldest.id}/history?limit=100`);
  const values = before.items.map(entry => entry.field === 'CREATED' ? `Created: ${entry.newValue}`
    : `${entry.oldValue ?? 'Unassigned'} → ${entry.newValue?.replace(/ \[[0-9a-f-]{36}\]$/, '') ?? 'Unassigned'}`);
  expect(before.items).toHaveLength(28);
  const item = card(page, oldest.title);
  await expand(item);
  await item.getByText('Change history', { exact: true }).click();
  const history = item.getByRole('list', { name: `Change history for ${oldest.title}` });
  await expect(historyValues(history)).toHaveText(values.slice(0, 25));
  await api(request, 'PUT', `/api/requests/${oldest.id}`, { title: oldest.title, description: 'Newest revision' });
  await item.getByRole('button', { name: 'Load older changes' }).click();
  await expect(historyValues(history)).toHaveText(values);
  expect(new Set(await historyValues(history).allTextContents()).size).toBe(28);
  await expect(item.getByRole('button', { name: 'Load older changes' })).toBeHidden();
  await item.getByRole('button', { name: 'Refresh history' }).click();
  const refreshed = ['Saved revision 26 → Newest revision', ...values];
  await expect(historyValues(history)).toHaveText(refreshed.slice(0, 25));
  await item.getByRole('button', { name: 'Load older changes' }).click();
  await expect(historyValues(history)).toHaveText(refreshed);
  expect(new Set(await historyValues(history).allTextContents()).size).toBe(29);
});
