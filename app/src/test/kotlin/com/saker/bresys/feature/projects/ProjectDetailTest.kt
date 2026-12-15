package com.saker.bresys.feature.projects

import com.saker.bresys.core.data.GithubRepository
import com.saker.bresys.core.data.PendingState
import com.saker.bresys.core.data.Project
import com.saker.bresys.core.data.ProjectDashboard
import com.saker.bresys.core.data.ProjectMetric
import com.saker.bresys.core.data.ProjectCommit
import com.saker.bresys.core.data.ProjectCommitFile
import com.saker.bresys.core.data.ProjectMetrics
import com.saker.bresys.core.data.ProjectPendingItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectDetailTest {

  @Test
  fun `seleciona projeto metrica mais recente e repositorio correspondente`() {
    val dashboard = dashboard(
      projectMetrics = listOf(
        ProjectMetric("project-1", LocalDate.parse("2026-10-12"), ProjectMetrics()),
        ProjectMetric("project-1", LocalDate.parse("2026-10-10"), ProjectMetrics()),
      ),
      githubRepositories = listOf(repository("other/repo"), repository("owner/repo")),
    )

    val detail = selectProjectDetail(dashboard, "projeto-exemplo")

    assertEquals("project-1", detail?.project?.id)
    assertEquals(LocalDate.parse("2026-10-12"), detail?.metric?.day)
    assertEquals("owner/repo", detail?.repository?.nameWithOwner)
  }

  @Test
  fun `seleciona projeto de software sem metrica`() {
    val detail = selectProjectDetail(dashboard(projectKind = "software"), "projeto-exemplo")

    assertEquals("project-1", detail?.project?.id)
    assertNull(detail?.metric)
  }

  @Test
  fun `permite projeto sem repositorio`() {
    val detail = selectProjectDetail(dashboard(projectRepo = null), "projeto-exemplo")

    assertNull(detail?.repository)
  }

  @Test
  fun `repo declarado ausente do dashboard fica sem repositorio`() {
    val detail = selectProjectDetail(dashboard(projectRepo = "owner/missing"), "projeto-exemplo")

    assertNull(detail?.repository)
  }

  @Test
  fun `repo declarado encontra repositorio ignorando caixa`() {
    val detail = selectProjectDetail(
      dashboard(
        projectRepo = "OWNER/REPO",
        githubRepositories = listOf(repository("owner/repo")),
      ),
      "projeto-exemplo",
    )

    assertEquals("owner/repo", detail?.repository?.nameWithOwner)
  }

  @Test
  fun `slug ausente nao seleciona projeto`() {
    assertNull(selectProjectDetail(dashboard(), "missing"))
  }

  @Test
  fun `somente itens resolvidos e congelados ficam esmaecidos`() {
    assertEquals(PendingItemStyle.NORMAL, PendingState.OPEN.toPendingItemStyle())
    assertEquals(PendingItemStyle.DIMMED, PendingState.RESOLVED.toPendingItemStyle())
    assertEquals(PendingItemStyle.DIMMED, PendingState.FROZEN.toPendingItemStyle())
  }

  @Test
  fun `formata horario no fuso recebido`() {
    val fetchedAt = Instant.parse("2026-10-12T01:05:00Z")

    assertEquals(
      "Lido do repositório em 11/10 às 22:05",
      fetchedAt.formatRepositoryReadAt(ZoneId.of("America/Sao_Paulo")),
    )
  }

  @Test
  fun `remove marcadores de markdown dos itens de pendencia`() {
    assertEquals("negrito", plainPendingText("**negrito**"))
    assertEquals("negrito", plainPendingText("__negrito__"))
    assertEquals("itálico", plainPendingText("*itálico*"))
    assertEquals("itálico", plainPendingText("_itálico_"))
    assertEquals("código", plainPendingText("`código`"))
    assertEquals("frase com negrito no meio", plainPendingText("frase com **negrito** no meio"))
    assertEquals("sem marcação", plainPendingText("sem marcação"))
    assertEquals("3 * 4 e snake_case", plainPendingText("3 * 4 e snake_case"))
    assertEquals("*", plainPendingText("*"))
    assertEquals("_", plainPendingText("_"))
    assertEquals("", plainPendingText(""))
  }

  @Test
  fun `estado do projeto vira estilo de chip`() {
    assertEquals(StatusChipStyle.IN_PROGRESS, "em andamento".toStatusChipStyle())
    assertEquals(StatusChipStyle.PAUSED, "pausado".toStatusChipStyle())
    assertEquals(StatusChipStyle.DONE, "concluído".toStatusChipStyle())
    assertEquals(StatusChipStyle.NEUTRAL, "arquivado".toStatusChipStyle())
  }

  @Test
  fun `rotulo do estado tem a primeira letra maiuscula`() {
    assertEquals("Em andamento", "em andamento".toStateLabel())
    assertEquals("Concluído", "concluído".toStateLabel())
    assertEquals("", "".toStateLabel())
  }

  @Test
  fun `data do status sai em dia mes e ano`() {
    assertEquals("12/10/2026", formatStatusUpdated("2026-10-12"))
  }

  @Test
  fun `data do status ilegivel volta como veio`() {
    assertEquals("ontem", formatStatusUpdated("ontem"))
  }

  @Test
  fun `data do commit sai no horario do app`() {
    assertEquals("12/10 às 22:05", formatCommitDate("2026-10-12T22:05:00-03:00"))
    assertEquals("12/10 às 22:05", formatCommitDate("2026-10-13T01:05:00+00:00"))
  }

  @Test
  fun `data do commit vazia volta como veio`() {
    assertEquals("", formatCommitDate(""))
  }

  @Test
  fun `data do commit fora do formato iso volta como veio`() {
    assertEquals("ontem", formatCommitDate("ontem"))
    assertEquals("2026-10-12", formatCommitDate("2026-10-12"))
  }

  @Test
  fun `pendencias so com abertos nao tem recolhidos`() {
    val split = splitPendingItems(listOf(pending("a", PendingState.OPEN), pending("b", PendingState.OPEN)))

    assertEquals(listOf("a", "b"), split.open.map { it.text })
    assertTrue(split.marked.isEmpty())
  }

  @Test
  fun `pendencias so com marcados nao tem visiveis`() {
    val split = splitPendingItems(listOf(pending("a", PendingState.RESOLVED), pending("b", PendingState.FROZEN)))

    assertTrue(split.open.isEmpty())
    assertEquals(listOf("a", "b"), split.marked.map { it.text })
  }

  @Test
  fun `pendencias mistas separam abertos de resolvidos e congelados na mesma ordem`() {
    val split = splitPendingItems(
      listOf(
        pending("a", PendingState.OPEN),
        pending("b", PendingState.FROZEN),
        pending("c", PendingState.OPEN),
        pending("d", PendingState.RESOLVED),
      ),
    )

    assertEquals(listOf("a", "c"), split.open.map { it.text })
    assertEquals(listOf("b", "d"), split.marked.map { it.text })
  }

  @Test
  fun `pendencias vazias nao tem abertos nem marcados`() {
    val split = splitPendingItems(emptyList())

    assertTrue(split.open.isEmpty())
    assertTrue(split.marked.isEmpty())
  }

  @Test
  fun `resumo do commit conta arquivos e linhas`() {
    assertEquals("3 arquivos, +40 -7", commit(filesTotal = 3, additions = 40, deletions = 7).changeSummary())
    assertEquals("1 arquivo, +1 -0", commit(filesTotal = 1, additions = 1).changeSummary())
  }

  @Test
  fun `resumo do commit sem total usa a lista de arquivos`() {
    val withFiles = commit(files = listOf(ProjectCommitFile("a.md", 1, 0), ProjectCommitFile("b.md", 2, 0)))

    assertEquals("2 arquivos, +0 -0", withFiles.changeSummary())
  }

  @Test
  fun `arquivos mostrados sao no maximo cinco e o resto vira contagem`() {
    val files = (1..5).map { ProjectCommitFile("f$it.md", it, 0) }

    val shown = commit(files = files, filesTotal = 9)

    assertEquals(5, shown.visibleFiles().size)
    assertEquals(4, shown.hiddenFilesCount())
  }

  @Test
  fun `lista maior que cinco corta nos cinco e conta o excedente`() {
    val files = (1..8).map { ProjectCommitFile("f$it.md", 1, 0) }

    val shown = commit(files = files, filesTotal = 8)

    assertEquals(listOf("f1.md", "f2.md", "f3.md", "f4.md", "f5.md"), shown.visibleFiles().map { it.path })
    assertEquals(3, shown.hiddenFilesCount())
  }

  @Test
  fun `sem excedente nao ha linha de arquivos a mais`() {
    assertEquals(0, commit(files = listOf(ProjectCommitFile("a.md", 1, 0)), filesTotal = 1).hiddenFilesCount())
    assertEquals(0, commit(filesTotal = 0).hiddenFilesCount())
  }

  @Test
  fun `caminho curto fica inteiro`() {
    assertEquals("docs/02-arquitetura.md", shortenPath("docs/02-arquitetura.md", maxLength = 30))
  }

  @Test
  fun `caminho longo perde o comeco e guarda o nome do arquivo`() {
    val shortened = shortenPath(
      "app/src/main/kotlin/com/saker/bresys/feature/projects/ProjectDetailScreen.kt",
      maxLength = 30,
    )

    assertEquals(30, shortened.length)
    assertTrue(shortened.startsWith("…"))
    assertTrue(shortened.endsWith("ProjectDetailScreen.kt"))
  }

  private fun pending(text: String, state: PendingState) = ProjectPendingItem(text, state)

  private fun commit(
    files: List<ProjectCommitFile> = emptyList(),
    filesTotal: Int = 0,
    additions: Int = 0,
    deletions: Int = 0,
  ) = ProjectCommit("abc1234", "mensagem", "", "2026-10-12T22:05:00-03:00", files, filesTotal, additions, deletions)

  private fun dashboard(
    projectKind: String = "content",
    projectRepo: String? = "owner/repo",
    projectMetrics: List<ProjectMetric> = emptyList(),
    githubRepositories: List<GithubRepository> = emptyList(),
  ) = ProjectDashboard(
    githubDays = emptyList(),
    githubRepositories = githubRepositories,
    githubCommitHours = emptyList(),
    projects = listOf(Project("project-1", "Projeto Exemplo", "projeto-exemplo", projectKind, projectRepo, true)),
    projectMetrics = projectMetrics,
    lastConnectorRun = null,
  )

  private fun repository(nameWithOwner: String) =
    GithubRepository(nameWithOwner, false, null, null, null)
}
